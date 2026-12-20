using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace Distribution.Api.Migrations;

[DbContext(typeof(DistributionDb))]
[Migration("202612200001_StoreClusters")]
public sealed class StoreClustersMigration : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder) => migrationBuilder.Sql("""
        CREATE TABLE store_clusters (
            id uuid PRIMARY KEY,
            name varchar(150) NOT NULL,
            normalized_name text NOT NULL,
            default_executive_id uuid REFERENCES users(id),
            is_active boolean NOT NULL,
            created_at timestamptz NOT NULL,
            created_by uuid NOT NULL,
            updated_at timestamptz NOT NULL,
            updated_by uuid
        );
        CREATE UNIQUE INDEX ix_store_clusters_active_name ON store_clusters(normalized_name) WHERE is_active;
        ALTER TABLE stores ADD COLUMN cluster_id uuid REFERENCES store_clusters(id);
        CREATE INDEX ix_stores_cluster_id_is_active ON stores(cluster_id, is_active);
        ALTER TABLE allocation_stops
            ADD COLUMN source_cluster_id uuid REFERENCES store_clusters(id),
            ADD COLUMN source_cluster_name varchar(150);
        """);

    protected override void Down(MigrationBuilder migrationBuilder) => migrationBuilder.Sql("""
        ALTER TABLE allocation_stops DROP COLUMN source_cluster_id, DROP COLUMN source_cluster_name;
        ALTER TABLE stores DROP COLUMN cluster_id;
        DROP TABLE store_clusters;
        """);
}
