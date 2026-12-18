using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;

namespace Distribution.Api.Migrations;

[DbContext(typeof(DistributionDb))]
[Migration("202612180002_ClientDiagnostics")]
public sealed class ClientDiagnosticsMigration : Migration
{
    protected override void Up(MigrationBuilder migrationBuilder) => migrationBuilder.Sql("""
        CREATE TABLE client_diagnostics (
            id uuid PRIMARY KEY,
            occurred_at timestamptz NOT NULL,
            received_at timestamptz NOT NULL,
            app_version varchar(24) NOT NULL,
            operation varchar(32) NOT NULL,
            code varchar(40) NOT NULL,
            status integer,
            request_id varchar(32)
        );
        CREATE INDEX ix_client_diagnostics_received_at ON client_diagnostics(received_at);
        """);

    protected override void Down(MigrationBuilder migrationBuilder) =>
        migrationBuilder.Sql("DROP TABLE client_diagnostics;");
}
