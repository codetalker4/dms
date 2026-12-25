using System.Security.Claims;
using System.Security.Cryptography;
using Microsoft.AspNetCore.Http.Features;
using Microsoft.EntityFrameworkCore;
using Microsoft.Net.Http.Headers;
using SkiaSharp;

namespace Distribution.Api;

public sealed class ImageBlob
{
    public Guid Id { get; set; } = Guid.CreateVersion7();
    public string ContentType { get; set; } = "image/webp";
    public short Width { get; set; }
    public short Height { get; set; }
    public int ByteLength { get; set; }
    public byte[] Sha256 { get; set; } = [];
    public byte[] Data { get; set; } = [];
    public DateTime CreatedAt { get; set; } = DateTime.UtcNow;
    public Guid CreatedBy { get; set; }
}

public interface IImageProcessor
{
    ImageBlob Process(byte[] source, Guid actor);
}

public sealed class ImageProcessor(IConfiguration config) : IImageProcessor
{
    public ImageBlob Process(byte[] source, Guid actor)
    {
        using var data = SKData.CreateCopy(source);
        using var codec = SKCodec.Create(data);
        if (codec is null)
        {
            var supportedHeader = source.AsSpan().StartsWith(new byte[] { 0xff, 0xd8 }) ||
                source.AsSpan().StartsWith(new byte[] { 0x89, 0x50, 0x4e, 0x47 }) ||
                source.Length >= 12 && source.AsSpan(8,4).SequenceEqual("WEBP"u8);
            throw supportedHeader ? InvalidImage() : new ApiError(415, "Choose a JPEG, PNG, or WebP image.", code: "unsupported_image");
        }
        Api.Check(codec.EncodedFormat != SKEncodedImageFormat.Gif, "Animated images are unavailable.", 422, "invalid_image");
        Api.Check(codec.EncodedFormat is SKEncodedImageFormat.Jpeg or SKEncodedImageFormat.Png or SKEncodedImageFormat.Webp,
            "Choose a JPEG, PNG, or WebP image.", 415, "unsupported_image");
        var width = codec.Info.Width;
        var height = codec.Info.Height;
        Api.Check(width > 0 && height > 0 && (long)width * height <= config.GetValue("Images:MaxSourcePixels", 16000000),
            "The image has too many pixels.", 422, "invalid_image");
        Api.Check(codec.FrameCount <= 1, "Animated images are unavailable.", 422, "invalid_image");
        var info = new SKImageInfo(width, height, SKColorType.Bgra8888, SKAlphaType.Premul);
        using var decoded = new SKBitmap(info);
        if (codec.GetPixels(info, decoded.GetPixels()) != SKCodecResult.Success) throw InvalidImage();

        var output = Math.Clamp(config.GetValue("Images:OutputSize", 192), 1, 256);
        var hard = Math.Clamp(config.GetValue("Images:HardMaxBytes", 20480), 1, 20480);
        var target = Math.Clamp(config.GetValue("Images:TargetBytes", 10240), 1, hard);
        var jpeg = string.Equals(config["Images:Format"], "jpeg", StringComparison.OrdinalIgnoreCase);
        (byte[] Data, int Size)? best = null;
        foreach (var size in new[] {output, 160, 128, 96}.Where(n => n <= output).Distinct())
        {
            using var square = new SKBitmap(size, size, true);
            using (var canvas = new SKCanvas(square))
            {
                canvas.Clear(SKColors.White);
                canvas.Translate(size / 2f, size / 2f);
                var scale = size / (float)Math.Min(width, height);
                canvas.Scale(scale);
                // Transform around the center so EXIF rotation and reflection retain the same crop.
                switch (codec.EncodedOrigin)
                {
                    case SKEncodedOrigin.TopRight: canvas.Scale(-1, 1); break;
                    case SKEncodedOrigin.BottomRight: canvas.RotateDegrees(180); break;
                    case SKEncodedOrigin.BottomLeft: canvas.Scale(1, -1); break;
                    case SKEncodedOrigin.LeftTop: canvas.RotateDegrees(90); canvas.Scale(1, -1); break;
                    case SKEncodedOrigin.RightTop: canvas.RotateDegrees(90); break;
                    case SKEncodedOrigin.RightBottom: canvas.RotateDegrees(90); canvas.Scale(-1, 1); break;
                    case SKEncodedOrigin.LeftBottom: canvas.RotateDegrees(-90); break;
                }
                using var image = SKImage.FromBitmap(decoded);
                canvas.DrawImage(image, -width / 2f, -height / 2f,
                    new SKSamplingOptions(SKFilterMode.Linear, SKMipmapMode.Linear));
            }
            using var cropped = SKImage.FromBitmap(square);
            for (int quality = 70; quality >= 30; quality -= 10)
            {
                using var encoded = cropped.Encode(jpeg ? SKEncodedImageFormat.Jpeg : SKEncodedImageFormat.Webp, quality);
                if (encoded is null || encoded.Size > hard) continue;
                best ??= (encoded.ToArray(), size);
                if (encoded.Size > target) continue;
                return Blob(encoded.ToArray(), size, actor, jpeg);
            }
        }
        return best is { } candidate ? Blob(candidate.Data, candidate.Size, actor, jpeg) : throw InvalidImage();
    }

    private static ApiError InvalidImage() => new(422, "The image could not be processed.", code: "invalid_image");

    private static ImageBlob Blob(byte[] bytes, int size, Guid actor, bool jpeg) => new()
    {
        Data = bytes, ByteLength = bytes.Length, Width = (short)size, Height = (short)size,
        ContentType = jpeg ? "image/jpeg" : "image/webp", CreatedBy = actor, Sha256 = SHA256.HashData(bytes)
    };
}

public static class ImageEndpoints
{
    private enum Owner { Product, Store, User }

    public static void Map(WebApplication app)
    {
        Add("/api/v1/products/{id:guid}/image", Owner.Product, Permissions.ProductsImageUpdate);
        Add("/api/v1/stores/{id:guid}/image", Owner.Store, null);
        Add("/api/v1/users/{id:guid}/image", Owner.User, Permissions.UsersImageUpdate);
        Add("/api/v1/me/image", Owner.User, Permissions.ProfileImageUpdateOwn);
        app.MapGet("/api/v1/images/{id:guid}", async (Guid id, HttpContext context, DistributionDb db) =>
        {
            var blob = await db.Images.AsNoTracking().SingleOrDefaultAsync(x => x.Id == id);
            if (blob is null) return Results.NotFound();
            context.Response.Headers.CacheControl = "private, max-age=31536000, immutable";
            return Results.File(blob.Data, blob.ContentType,
                entityTag: new EntityTagHeaderValue("\"" + Convert.ToHexStringLower(blob.Sha256) + "\""));
        }).RequireAuthorization();

        void Add(string route, Owner kind, string? permission)
        {
            RouteHandlerBuilder put = app.MapPut(route, (HttpContext ctx, DistributionDb db,
                IConfiguration cfg, IImageProcessor processor) => Change(ctx, kind, db, cfg, processor));
            RouteHandlerBuilder delete = app.MapDelete(route, (HttpContext ctx, DistributionDb db,
                IConfiguration cfg) => Change(ctx, kind, db, cfg, null));
            foreach (var handler in new[] { put, delete })
                if (permission is null) handler.RequireAuthorization();
                else handler.RequireAuthorization(permission);
        }
    }

    private static async Task<IResult> Change(HttpContext context, Owner kind, DistributionDb db,
        IConfiguration config, IImageProcessor? processor)
    {
        var user = context.User;
        var actor = Api.UserId(user);
        var ownerId = context.GetRouteValue("id") is string id ? Guid.Parse(id) : actor;
        var anyStore = user.HasClaim("permission", Permissions.StoresImageUpdate);
        if (kind == Owner.Store && !anyStore)
        {
            if (!user.HasClaim("permission", Permissions.StoresImageUpdateOwn)) return Results.Forbid();
            var owner = await db.Stores.Where(s => s.Id == ownerId).Select(s => (Guid?)s.CreatedBy).SingleOrDefaultAsync();
            if (owner is null) return Results.NotFound();
            if (owner != actor) return Results.Forbid();
        }

        ImageBlob? replacement = null;
        if (processor is not null)
        {
            var limit = Math.Clamp(config.GetValue("Images:MaxUploadBytes", 5242880), 1, 5242880);
            var requestLimit = (long)limit + 65536;
            if (context.Features.Get<IHttpMaxRequestBodySizeFeature>() is { IsReadOnly: false } feature)
                feature.MaxRequestBodySize = requestLimit;
            Api.Check(context.Request.ContentLength is not long length || length <= requestLimit,
                "The upload is too large.", 413, "image_too_large");
            Api.Check(context.Request.HasFormContentType, "Upload an image as multipart form data.", 415, "unsupported_image");
            // Buffer only in memory, with the request limit above bounding the full form.
            context.Features.Set<IFormFeature>(new FormFeature(context.Request, new FormOptions
            {
                MemoryBufferThreshold = (int)requestLimit, MultipartBodyLengthLimit = requestLimit
            }));
            IFormCollection form;
            try { form = await context.Request.ReadFormAsync(context.RequestAborted); }
            catch (InvalidDataException) { throw new ApiError(400, "The image form could not be read.", code: "invalid_image_form"); }
            var file = form.Files.GetFile("file");
            Api.Validate(("file", file is not null && file.Length > 0, "Choose an image."));
            Api.Check(file!.Length <= limit, "The upload is too large.", 413, "image_too_large");
            using var buffer = new MemoryStream((int)file.Length);
            await file.CopyToAsync(buffer, context.RequestAborted);
            replacement = processor.Process(buffer.ToArray(), actor);
        }

        await using var transaction = await db.Database.BeginTransactionAsync(context.RequestAborted);
        Guid? old;
        switch (kind)
        {
            case Owner.Product:
                await db.Database.ExecuteSqlInterpolatedAsync($"SELECT 1 FROM products WHERE id = {ownerId} FOR UPDATE");
                var product = await db.Products.FindAsync(ownerId);
                if (product is null) return Results.NotFound();
                old = product.ImageId;
                product.ImageId = replacement?.Id;
                break;
            case Owner.Store:
                await db.Database.ExecuteSqlInterpolatedAsync($"SELECT 1 FROM stores WHERE id = {ownerId} FOR UPDATE");
                var store = await db.Stores.FindAsync(ownerId);
                if (store is null) return Results.NotFound();
                old = store.ImageId;
                store.ImageId = replacement?.Id;
                break;
            default:
                await db.Database.ExecuteSqlInterpolatedAsync($"SELECT 1 FROM users WHERE id = {ownerId} FOR UPDATE");
                var account = await db.Users.FindAsync(ownerId);
                if (account is null) return Results.NotFound();
                old = account.ImageId;
                account.ImageId = replacement?.Id;
                break;
        }
        if (replacement is not null) db.Images.Add(replacement);
        await db.SaveChangesAsync(context.RequestAborted);
        if (old.HasValue) await db.Images.Where(x => x.Id == old).ExecuteDeleteAsync(context.RequestAborted);
        await transaction.CommitAsync(context.RequestAborted);
        return replacement is null ? Results.NoContent() : Results.Ok(new { imageId = replacement.Id });
    }
}
