using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json.Nodes;
using Distribution.Api;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Microsoft.Extensions.DependencyInjection;
using Npgsql;
using SkiaSharp;
using Xunit;

namespace Distribution.IntegrationTests;

[Collection("postgres")]
public sealed class FeaturePlanTests(ApiFixture fixture)
{
    [Fact]
    public async Task Feature_migrations_preserve_existing_product_data_and_can_roll_back()
    {
        await using var scope = fixture.Services.CreateAsyncScope();
        var source = scope.ServiceProvider.GetRequiredService<DistributionDb>();
        var connection = new NpgsqlConnectionStringBuilder(source.Database.GetConnectionString());
        var name = "distribution_feature_migration_" + Guid.NewGuid().ToString("N")[..16];
        await using var admin = new NpgsqlConnection(connection.ConnectionString);
        await admin.OpenAsync();
        await using (var create = new NpgsqlCommand($"CREATE DATABASE {name}", admin))
            await create.ExecuteNonQueryAsync();
        connection.Database = name;
        try
        {
            var options = new DbContextOptionsBuilder<DistributionDb>().UseNpgsql(connection.ConnectionString)
                .UseSnakeCaseNamingConvention().Options;
            await using var db = new DistributionDb(options);
            var migrator = db.GetService<IMigrator>();
            // The existing migration IDs have 12-digit prefixes, so resolve the
            // migration name using the same generator the EF migrator uses.
            const string previousId = "202612220001_DispatchHierarchy";
            Assert.Contains(previousId, db.Database.GetMigrations());
            var previous = db.GetService<IMigrationsIdGenerator>().GetName(previousId);
            await migrator.MigrateAsync(previous);
            var productId = Guid.CreateVersion7();
            await db.Database.ExecuteSqlInterpolatedAsync($"""
                INSERT INTO products(id, sku, name, unit_of_measure, quantity_on_hand, default_price, is_active,
                    created_at, updated_at, created_by)
                VALUES ({productId}, 'MIGRATION-SKU', 'Legacy product', 'box', 32, 55, true, now(), now(), {Guid.Empty})
                """);
            await migrator.MigrateAsync();
            var migrated = await db.Products.AsNoTracking().SingleAsync(p => p.Id == productId);
            Assert.Null(migrated.ImageId);
            Assert.Equal(32, migrated.QuantityOnHand);
            await migrator.MigrateAsync(previous);
            var persisted = await db.Database.SqlQuery<int>(
                $"SELECT quantity_on_hand AS \"Value\" FROM products WHERE id = {productId}").SingleAsync();
            Assert.Equal(32, persisted);
        }
        finally
        {
            await using var drop = new NpgsqlCommand($"DROP DATABASE {name} WITH (FORCE)", admin);
            await drop.ExecuteNonQueryAsync();
        }
    }

    [Fact]
    public async Task Photos_are_owned_replaced_and_served_with_conditional_caching()
    {
        var product = await TestData.Product(fixture, 10, 100);
        var store = await TestData.Store(fixture);
        var productPath = $"/api/v1/products/{product}/image";
        var managerId = (await Get(fixture.Manager, "/api/v1/auth/me"))["id"]!.GetValue<Guid>();
        using var forbidden = await fixture.Executive.PutAsync(productPath, Png());
        Assert.Equal(HttpStatusCode.Forbidden, forbidden.StatusCode);
        using var otherStore = await fixture.Executive.PutAsync($"/api/v1/stores/{store}/image", Png());
        Assert.Equal(HttpStatusCode.Forbidden, otherStore.StatusCode);
        using var self = await fixture.Executive.PutAsync($"/api/v1/me/image?id={managerId}", Png());
        self.EnsureSuccessStatusCode();
        Assert.Null((await Get(fixture.Manager, "/api/v1/auth/me"))["imageId"]);
        Assert.NotNull((await Get(fixture.Executive, "/api/v1/auth/me"))["imageId"]);
        using var invalid = await fixture.Manager.PutAsync(productPath, File([0, 1, 2]));
        Assert.Equal(HttpStatusCode.UnsupportedMediaType, invalid.StatusCode);

        using var first = await fixture.Manager.PutAsync(productPath, Png());
        first.EnsureSuccessStatusCode();
        var firstId = (await ApiFixture.Json(first))["imageId"]!.GetValue<Guid>();
        var photo = $"/api/v1/images/{firstId}";
        using var unauthenticated = await fixture.Anonymous.GetAsync(photo);
        Assert.Equal(HttpStatusCode.Unauthorized, unauthenticated.StatusCode);
        using var image = await fixture.Manager.GetAsync(photo);
        image.EnsureSuccessStatusCode();
        Assert.Equal("image/webp", image.Content.Headers.ContentType?.MediaType);
        var bytes = await image.Content.ReadAsByteArrayAsync();
        Assert.InRange(bytes.Length, 1, 20480);
        using var bitmap = SKBitmap.Decode(bytes);
        Assert.Equal(192, bitmap.Width);
        Assert.Equal(bitmap.Width, bitmap.Height);
        using var conditional = new HttpRequestMessage(HttpMethod.Get, photo);
        conditional.Headers.IfNoneMatch.Add(image.Headers.ETag!);
        using var cached = await fixture.Manager.SendAsync(conditional);
        Assert.Equal(HttpStatusCode.NotModified, cached.StatusCode);

        using var second = await fixture.Manager.PutAsync(productPath, Png());
        second.EnsureSuccessStatusCode();
        var secondId = (await ApiFixture.Json(second))["imageId"]!.GetValue<Guid>();
        Assert.NotEqual(firstId, secondId);
        Assert.Equal(secondId, (await Get(fixture.Manager, $"/api/v1/products/{product}"))["imageId"]!.GetValue<Guid>());
        using var old = await fixture.Manager.GetAsync(photo);
        Assert.Equal(HttpStatusCode.NotFound, old.StatusCode);
        using var removed = await fixture.Manager.DeleteAsync(productPath);
        Assert.Equal(HttpStatusCode.NoContent, removed.StatusCode);
        Assert.Null((await Get(fixture.Manager, $"/api/v1/products/{product}"))["imageId"]);
    }

    [Fact]
    public async Task Direct_delivery_retries_deduct_once_and_void_updates_reports_and_stock()
    {
        var store = await TestData.Store(fixture);
        var product = await TestData.Product(fixture, 10, 100);
        var create = $"/api/v1/stores/{store}/deliveries";
        using var catalog = await fixture.Executive.GetAsync($"/api/v1/deliveries/catalog?storeId={store}");
        catalog.EnsureSuccessStatusCode();
        using var price = await fixture.Executive.PostAsJsonAsync(create, Delivery(product, 4, 79.99m));
        Assert.Equal(HttpStatusCode.UnprocessableEntity, price.StatusCode);
        using var tooMuch = await fixture.Executive.PostAsJsonAsync(create, Delivery(product, 11, 100));
        Assert.Equal(HttpStatusCode.Conflict, tooMuch.StatusCode);
        var body = Delivery(product, 6, 95);
        var responses = await Task.WhenAll(fixture.Executive.PostAsJsonAsync(create, body),
            fixture.Executive.PostAsJsonAsync(create, body));
        using var first = responses[0];
        using var second = responses[1];
        Assert.All(responses, r=>Assert.Equal(HttpStatusCode.Created,r.StatusCode));
        var id = (await ApiFixture.Json(first))["id"]!.GetValue<Guid>();
        Assert.Equal(id,(await ApiFixture.Json(second))["id"]!.GetValue<Guid>());
        var ours = await Get(fixture.Executive, $"/api/v1/me/store-deliveries?storeId={store}&recent=true");
        Assert.Single(ours["items"]!.AsArray());
        Assert.Equal(4,(await Get(fixture.Manager,$"/api/v1/products/{product}"))["quantityOnHand"]!.GetValue<int>());
        var report = await Get(fixture.Manager,$"/api/v1/reports/deliveries?storeId={store}&sort=amount");
        Assert.Single(report["items"]!.AsArray());
        Assert.Equal(570m,report["totals"]!["totalAmount"]!.GetValue<decimal>());
        using var denied = await fixture.Executive.PostAsJsonAsync($"/api/v1/deliveries/{id}/void",new {reason="Wrong entry"});
        Assert.Equal(HttpStatusCode.Forbidden,denied.StatusCode);
        using var reversed = await fixture.Manager.PostAsJsonAsync($"/api/v1/deliveries/{id}/void",new {reason="Wrong entry"});
        Assert.Equal(HttpStatusCode.NoContent,reversed.StatusCode);
        using var twice = await fixture.Manager.PostAsJsonAsync($"/api/v1/deliveries/{id}/void",new {reason="Wrong entry"});
        Assert.Equal(HttpStatusCode.Conflict,twice.StatusCode);
        Assert.Equal(10,(await Get(fixture.Manager,$"/api/v1/products/{product}"))["quantityOnHand"]!.GetValue<int>());
        var history = await Get(fixture.Manager,$"/api/v1/reports/products/{product}/quantity-history?view=report&tz=Asia%2FKolkata");
        var kinds = history["items"]!.AsArray();
        Assert.Contains(kinds,row=>row!["changeType"]!.ToString()=="FieldDelivery" && row["referenceName"] is not null);
        Assert.Contains(kinds,row=>row!["changeType"]!.ToString()=="FieldDeliveryReversal");
        using var csv = await fixture.Manager.GetAsync($"/api/v1/reports/deliveries/export?storeId={store}&tz=Asia%2FKolkata");
        csv.EnsureSuccessStatusCode();
        var csvBytes=await csv.Content.ReadAsByteArrayAsync();
        Assert.True(csvBytes.AsSpan().StartsWith(new byte[]{0xef,0xbb,0xbf}));
        Assert.Contains("Time (local),Time (UTC)",System.Text.Encoding.UTF8.GetString(csvBytes));
        var legacy = await Get(fixture.Manager,$"/api/v1/reports/products/{product}/quantity-history");
        Assert.IsType<JsonArray>(legacy);
    }

    private static object Delivery(Guid product, int quantity, decimal price) =>
        new { idempotencyKey = Guid.NewGuid(), items = new[] { new { productId=product, quantity,unitPrice=price } } };

    [Fact]
    public async Task Assignment_and_direct_delivery_share_the_central_stock_limit()
    {
        var store = await TestData.Store(fixture);
        var product = await TestData.Product(fixture, 10, 100);
        var draft = await TestData.Allocation(fixture, product, (store, 7, null, false));
        var results = await Task.WhenAll(
            fixture.Manager.PostAsync($"/api/v1/allocations/{draft}/assign", null),
            fixture.Executive.PostAsJsonAsync($"/api/v1/stores/{store}/deliveries", Delivery(product, 7, 100)));
        using var assigned = results[0];
        using var direct = results[1];
        Assert.Single(results, response => response.IsSuccessStatusCode);
        Assert.Single(results, response => response.StatusCode == HttpStatusCode.Conflict);
        var snapshot = await Get(fixture.Manager, $"/api/v1/products/{product}");
        Assert.Equal(3, snapshot["quantityOnHand"]!.GetValue<int>());

        using var managerDelivery = await fixture.Manager.PostAsJsonAsync($"/api/v1/stores/{store}/deliveries", Delivery(product, 1, 100));
        managerDelivery.EnsureSuccessStatusCode();
        var managerId = (await ApiFixture.Json(managerDelivery))["id"]!.GetValue<Guid>();
        using var other = await fixture.Executive.GetAsync($"/api/v1/deliveries/{managerId}");
        Assert.Equal(HttpStatusCode.NotFound, other.StatusCode);
        var recent = await Get(fixture.Executive,$"/api/v1/stores/{store}/deliveries");
        Assert.DoesNotContain(recent["items"]!.AsArray(), row => row!["id"]!.GetValue<Guid>() == managerId);
    }

    private static async Task<JsonNode> Get(HttpClient client,string path)
    {
        using var response=await client.GetAsync(path);
        response.EnsureSuccessStatusCode();
        return await ApiFixture.Json(response);
    }

    private static MultipartFormDataContent Png()
    {
        using var bitmap = new SKBitmap(340, 250);
        bitmap.Erase(SKColors.Transparent);
        using var image = SKImage.FromBitmap(bitmap);
        using var encoded = image.Encode(SKEncodedImageFormat.Png, 100);
        return File(encoded.ToArray());
    }

    private static MultipartFormDataContent File(byte[] bytes)
    {
        var form = new MultipartFormDataContent();
        var part = new ByteArrayContent(bytes);
        part.Headers.ContentType = new MediaTypeHeaderValue("image/jpeg");
        form.Add(part, "file", "photo.jpg");
        return form;
    }
}
