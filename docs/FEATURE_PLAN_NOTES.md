# Images, direct deliveries, and reports

The .NET API uses permission claims registered from `Permissions.All` and seeded by `Seed.Run`. Products, stores and Identity users currently have no photo storage. Store ownership is recorded in `CreatedBy`. Allocation assignment and warehouse fulfillment already use separate stock and vehicle workflows.

- Add optional image IDs and a separate PostgreSQL image table. Use the existing Android session for image requests.
- Add direct deliveries and reversals to the central inventory ledger. Keep assignment and warehouse reconciliation in their existing routes.
- Add report views alongside the existing array responses. Format labels, dates and tables in Compose and share CSV files through Android.

## Verification

- Native PostgreSQL tests cover permission and ownership checks, photo replacement and caching, delivery retries and stock reversal, assignment contention, filtered report totals, CSV encoding, and migration and rollback with existing data.
- The demo seed created three photos and three deliveries against a disposable local API database.
- The emulator suite covers reports, direct-delivery shortfalls, assigned delivery navigation, fulfillment, and store cluster selection. The report checks were repeated at 130% font scale in light and dark mode.
- Updated screenshots at 1080×2340 in light mode show the [Reports home](feature-report-verification/reports-home.png) and [Deliveries report empty state](feature-report-verification/deliveries-report-empty.png). The 720×1280 dark-mode captures show the [Reports home](feature-report-verification/narrow-dark-reports-home.png) and [Deliveries report empty state](feature-report-verification/narrow-dark-deliveries-report-empty.png).
