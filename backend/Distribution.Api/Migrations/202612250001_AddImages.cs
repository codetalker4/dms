using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace Distribution.Api.Migrations;

[DbContext(typeof(DistributionDb))]
[Migration("202612250001_AddImages")]
public sealed class AddImages : Migration
{
    protected override void Up(MigrationBuilder builder) => builder.Sql("""
        CREATE TABLE images (
            id uuid PRIMARY KEY,
            content_type varchar(30) NOT NULL,
            width smallint NOT NULL CHECK (width > 0),
            height smallint NOT NULL CHECK (height = width),
            byte_length integer NOT NULL CHECK (byte_length BETWEEN 1 AND 20480),
            sha256 bytea NOT NULL,
            data bytea NOT NULL CHECK (octet_length(data) = byte_length),
            created_at timestamptz NOT NULL,
            created_by uuid NOT NULL REFERENCES users(id)
        );
        ALTER TABLE products ADD COLUMN image_id uuid REFERENCES images(id) ON DELETE SET NULL;
        ALTER TABLE stores ADD COLUMN image_id uuid REFERENCES images(id) ON DELETE SET NULL;
        ALTER TABLE users ADD COLUMN image_id uuid REFERENCES images(id) ON DELETE SET NULL;
        """);

    protected override void Down(MigrationBuilder builder) => builder.Sql("""
        ALTER TABLE users DROP COLUMN image_id;
        ALTER TABLE stores DROP COLUMN image_id;
        ALTER TABLE products DROP COLUMN image_id;
        DROP TABLE images;
        """);
}
