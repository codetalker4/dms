using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace Distribution.Api.Migrations;

[DbContext(typeof(DistributionDb))]
[Migration("202612180001_DispatchPoint")]
public sealed class DispatchPointMigration:Migration
{
    protected override void Up(MigrationBuilder migrationBuilder)=>migrationBuilder.Sql("CREATE TABLE dispatch_points (id integer PRIMARY KEY CHECK(id=1), name text NOT NULL, latitude double precision NOT NULL, longitude double precision NOT NULL, updated_at timestamptz NOT NULL, updated_by uuid NOT NULL);");
    protected override void Down(MigrationBuilder migrationBuilder)=>migrationBuilder.Sql("DROP TABLE dispatch_points;");
}
