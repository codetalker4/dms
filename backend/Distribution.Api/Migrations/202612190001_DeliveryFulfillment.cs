using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace Distribution.Api.Migrations;

[DbContext(typeof(DistributionDb))]
[Migration("202612190001_DeliveryFulfillment")]
public sealed class DeliveryFulfillmentMigration : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder) => migrationBuilder.Sql("""
        ALTER TABLE delivery_allocations
            ADD COLUMN tracking_enabled boolean NOT NULL DEFAULT false,
            ADD COLUMN fulfillment_revision integer NOT NULL DEFAULT 0,
            ADD COLUMN ready_for_warehouse_at timestamptz,
            ADD COLUMN completed_at timestamptz;

        CREATE TABLE fulfillment_events (
            allocation_id uuid NOT NULL REFERENCES delivery_allocations(id),
            revision integer NOT NULL,
            request_id uuid NOT NULL,
            actor_id uuid NOT NULL,
            occurred_at timestamptz NOT NULL,
            kind text NOT NULL,
            stop_id uuid REFERENCES allocation_stops(id),
            note text,
            command text NOT NULL,
            data text NOT NULL,
            PRIMARY KEY (allocation_id, revision),
            UNIQUE (allocation_id, request_id)
        );
        """);

    protected override void Down(MigrationBuilder migrationBuilder) => migrationBuilder.Sql("""
        DROP TABLE fulfillment_events;
        ALTER TABLE delivery_allocations
            DROP COLUMN tracking_enabled,
            DROP COLUMN fulfillment_revision,
            DROP COLUMN ready_for_warehouse_at,
            DROP COLUMN completed_at;
        """);
}
