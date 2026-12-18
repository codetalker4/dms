using System.Diagnostics;
using System.Globalization;
using System.Threading.RateLimiting;
using System.Text.Json;
using Microsoft.AspNetCore.Diagnostics;
using Microsoft.AspNetCore.Mvc;
using Microsoft.AspNetCore.RateLimiting;
using Microsoft.EntityFrameworkCore;
using Npgsql;

namespace Distribution.Api;

public static class ApiDiagnostics
{
    public static void ConfigureLimits(RateLimiterOptions options)
    {
        options.RejectionStatusCode = 429;
        options.AddPolicy("auth", context => Limit(context, 15));
        options.AddPolicy("diagnostics", context => Limit(context, 30));
        options.OnRejected = async (context, _) =>
        {
            if (context.Lease.TryGetMetadata(MetadataName.RetryAfter, out var delay))
                context.HttpContext.Response.Headers.RetryAfter = Math.Ceiling(delay.TotalSeconds).ToString(CultureInfo.InvariantCulture);
            await Write(context.HttpContext, 429);
        };
    }

    private static RateLimitPartition<string> Limit(HttpContext context, int permits) =>
        RateLimitPartition.GetFixedWindowLimiter(context.Connection.RemoteIpAddress?.ToString() ?? "unknown",
            _ => new FixedWindowRateLimiterOptions { PermitLimit = permits, Window = TimeSpan.FromMinutes(1) });

    public static void Use(WebApplication app)
    {
        var logger = app.Services.GetRequiredService<ILoggerFactory>().CreateLogger("Distribution.Requests");
        app.Use(async (context, next) =>
        {
            var requestId = Guid.NewGuid().ToString("N");
            context.TraceIdentifier = requestId;
            context.Response.Headers["X-Request-ID"] = requestId;
            context.Response.OnStarting(() =>
            {
                context.Response.Headers["X-Request-ID"] = requestId;
                return Task.CompletedTask;
            });
            var start = Stopwatch.GetTimestamp();
            await next(context);
            var route = (context.GetEndpoint() as RouteEndpoint)?.RoutePattern.RawText ?? "unmatched";
            logger.LogInformation("Request {RequestId} {Method} {Route} {Status} {ErrorCode} {ElapsedMs}ms",
                requestId, context.Request.Method, route, context.Response.StatusCode,
                context.Items[typeof(ApiDiagnostics)], Stopwatch.GetElapsedTime(start).TotalMilliseconds);
        });
        app.UseExceptionHandler(new ExceptionHandlerOptions { SuppressDiagnosticsCallback = _ => true, ExceptionHandler = async context =>
        {
            var error = context.Features.Get<IExceptionHandlerFeature>()?.Error;
            var postgres = error as PostgresException ?? error?.InnerException as PostgresException;
            var status = error switch
            {
                ApiError known => known.Status,
                BadHttpRequestException malformed => malformed.StatusCode,
                DbUpdateConcurrencyException => 409,
                _ when postgres?.SqlState is "40001" or "23505" => 409,
                _ when postgres?.SqlState is "42P01" or "57P01" or "57P02" or "57P03" => 503,
                NpgsqlException { IsTransient: true } => 503,
                _ when error?.InnerException is NpgsqlException { IsTransient: true } => 503,
                _ => 500
            };
            if (status >= 500)
                logger.LogError("Request {RequestId} failed with {ExceptionType} (database code {DatabaseCode})",
                    context.TraceIdentifier, error?.GetType().Name, postgres?.SqlState);
            var knownError = error as ApiError;
            await Write(context, status, knownError?.Code, status < 500 ? knownError?.Message : null, knownError?.Extra);
        }});
        app.UseStatusCodePages(context => Write(context.HttpContext, context.HttpContext.Response.StatusCode));
    }

    public static Task Write(HttpContext context, int status, string? code = null, string? title = null,
        Dictionary<string, object>? extra = null)
    {
        var (defaultCode, defaultTitle) = status switch
        {
            400 => ("invalid_request", "Check the information you entered and try again."),
            401 => ("sign_in_required", "Sign in again to continue."),
            403 => ("permission_denied", "You don’t have permission to do this."),
            404 => ("not_found", "This information could not be found."),
            409 => ("conflict", "The information may have changed. Refresh and try again."),
            413 => ("request_too_large", "The request is too large."),
            429 => ("rate_limited", "Too many attempts. Wait before trying again."),
            503 => ("service_unavailable", "The service is temporarily unavailable. Try again shortly."),
            >= 500 => ("server_error", "The server couldn’t complete this request."),
            _ => ("request_failed", "The request couldn’t be completed.")
        };
        var problem = new ProblemDetails { Status = status, Title = title ?? defaultTitle };
        if (extra != null)
            foreach (var (key, value) in extra) problem.Extensions[key] = value;
        problem.Extensions["code"] = code ?? defaultCode;
        problem.Extensions["requestId"] = context.TraceIdentifier;
        context.Items[typeof(ApiDiagnostics)] = code ?? defaultCode;
        context.Response.StatusCode = status;
        return context.Response.WriteAsJsonAsync(problem, options: null,
            contentType: "application/problem+json", cancellationToken: context.RequestAborted);
    }

    public static void Map(WebApplication app)
    {
        app.MapGet("/health/ready", async (DistributionDb database, HttpContext context) =>
        {
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(context.RequestAborted);
            timeout.CancelAfter(TimeSpan.FromSeconds(2));
            try
            {
                if (await database.Database.CanConnectAsync(timeout.Token))
                {
                    await context.Response.WriteAsJsonAsync(new { status = "ready" }, context.RequestAborted);
                    return;
                }
            }
            catch (OperationCanceledException) when (!context.RequestAborted.IsCancellationRequested) { }
            await Write(context, 503);
        }).AllowAnonymous();

        app.MapPost("/api/v1/diagnostics/events", SaveEvents)
            .AllowAnonymous().RequireRateLimiting("diagnostics");
    }

    private static async Task<IResult> SaveEvents(HttpRequest request, DistributionDb database,
        CancellationToken cancellation)
    {
        const int maxBytes = 32 * 1024;
        var payload = new byte[maxBytes + 1];
        var size = await request.Body.ReadAtLeastAsync(payload, payload.Length, false, cancellation);
        if (size > maxBytes) throw new ApiError(413, "Diagnostics batch is too large");
        ClientDiagnostic?[]? events;
        try { events = JsonSerializer.Deserialize<ClientDiagnostic?[]>(payload.AsSpan(0, size), JsonSerializerOptions.Web); }
        catch (JsonException) { throw new ApiError(400, "Invalid diagnostics batch", code: "invalid_diagnostics"); }
        var now = DateTimeOffset.UtcNow;
        if (events is null || events.Length is < 1 or > 20 || events.Any(item => item is null || !item.IsValid(now)))
            throw new ApiError(400, "Invalid diagnostics batch", code: "invalid_diagnostics");

        await using var transaction = await database.Database.BeginTransactionAsync(cancellation);
        foreach (var item in events.OfType<ClientDiagnostic>())
        {
            await database.Database.ExecuteSqlInterpolatedAsync($"""
                INSERT INTO client_diagnostics (id, occurred_at, received_at, app_version, operation, code, status, request_id)
                VALUES ({item.Id}, {item.OccurredAt.ToUniversalTime()}, {now}, {item.AppVersion}, {item.Operation}, {item.Code}, {item.Status}, {item.RequestId})
                ON CONFLICT (id) DO NOTHING
                """, cancellation);
        }
        await transaction.CommitAsync(cancellation);
        return Results.NoContent();
    }

    public record ClientDiagnostic(Guid Id, DateTimeOffset OccurredAt, string AppVersion,
        string Operation, string Code, int? Status, string? RequestId)
    {
        private static readonly HashSet<string> Operations = new()
        {
            "sign_in", "session", "sign_out", "connection", "stores", "products", "stock",
            "users", "allocations", "deliveries", "pricing", "dispatch_point", "reports",
            "export", "gps", "map", "navigation", "application"
        };
        private static readonly HashSet<string> Codes = new()
        {
            "offline", "dns", "unreachable", "timeout", "tls", "network_error", "configuration",
            "invalid_response", "service_unavailable", "server_error", "rate_limited", "session_storage",
            "app_error", "write_unconfirmed", "gps_timeout", "gps_failed", "map_unavailable",
            "navigation_unavailable", "export_unavailable"
        };

        public bool IsValid(DateTimeOffset now) => Id != Guid.Empty && OccurredAt > now.AddDays(-8)
            && OccurredAt < now.AddHours(1) && AppVersion is { Length: > 0 and <= 24 }
            && AppVersion.All(character => char.IsAsciiDigit(character) || character == '.')
            && Operations.Contains(Operation) && Codes.Contains(Code)
            && (Status is null or (>= 100 and <= 599))
            && (RequestId is null || Guid.TryParseExact(RequestId, "N", out _));
    }
}

public sealed class DiagnosticRetention(IServiceScopeFactory scopes, ILogger<DiagnosticRetention> logger)
    : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        using var timer = new PeriodicTimer(TimeSpan.FromHours(24));
        do
        {
            try
            {
                await using var scope = scopes.CreateAsyncScope();
                var database = scope.ServiceProvider.GetRequiredService<DistributionDb>();
                var cutoff = DateTimeOffset.UtcNow.AddDays(-30);
                await database.Database.ExecuteSqlInterpolatedAsync(
                    $"DELETE FROM client_diagnostics WHERE received_at < {cutoff}", stoppingToken);
            }
            catch (Exception error) when (!stoppingToken.IsCancellationRequested)
            {
                logger.LogWarning("Diagnostic retention failed with {ExceptionType}", error.GetType().Name);
            }
        } while (await timer.WaitForNextTickAsync(stoppingToken));
    }
}
