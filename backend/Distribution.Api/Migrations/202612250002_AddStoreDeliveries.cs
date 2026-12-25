using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace Distribution.Api.Migrations;

[DbContext(typeof(DistributionDb))]
[Migration("202612250002_AddStoreDeliveries")]
public sealed class AddStoreDeliveries : Migration
{
    protected override void Up(MigrationBuilder builder) => builder.Sql("""
        CREATE TABLE store_deliveries (
            id uuid PRIMARY KEY, store_id uuid NOT NULL REFERENCES stores(id),
            created_by uuid NOT NULL REFERENCES users(id), delivered_at timestamptz NOT NULL,
            status text NOT NULL CHECK (status IN ('Completed','Voided')),
            total_amount numeric(24,2) NOT NULL, notes varchar(500),
            idempotency_key uuid NOT NULL, latitude double precision, longitude double precision,
            gps_accuracy_meters real, voided_at timestamptz, voided_by uuid REFERENCES users(id),
            void_reason varchar(500), UNIQUE (created_by, idempotency_key)
        );
        CREATE INDEX store_deliveries_store_time ON store_deliveries (store_id, delivered_at DESC);
        CREATE INDEX store_deliveries_actor_time ON store_deliveries (created_by, delivered_at DESC);
        CREATE INDEX store_deliveries_time ON store_deliveries (delivered_at);
        CREATE TABLE store_delivery_items (
            id uuid PRIMARY KEY, delivery_id uuid NOT NULL REFERENCES store_deliveries(id) ON DELETE CASCADE,
            product_id uuid NOT NULL REFERENCES products(id), sku_snapshot text NOT NULL, product_name_snapshot text NOT NULL,
            quantity integer NOT NULL CHECK (quantity > 0),
            default_price_snapshot numeric(12,2) NOT NULL, suggested_price_snapshot numeric(12,2) NOT NULL,
            unit_price numeric(12,2) NOT NULL CHECK (unit_price > 0),
            line_total numeric(24,2) NOT NULL, UNIQUE (delivery_id, product_id)
        );
        """);

    protected override void Down(MigrationBuilder builder) =>
        builder.Sql("DROP TABLE store_delivery_items; DROP TABLE store_deliveries;");
}
