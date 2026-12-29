# PostgreSQL protection plan

Approval is required before any infrastructure change. The production Railway inventory showed one standalone Postgres node, no scheduled or manual volume backups and PITR disabled. Spring logs showed PostgreSQL 18.7 and Flyway schema 23. Confirm the deployed image, volume size, plan, pgvector compatibility and available capacity before scheduling work.

## First protection window

1. Agree on acceptable data loss and recovery time with the owner. Record the database service, volume, UTC time, image tag, extension versions and connection consumers. Include the backend, AI service and any jobs with direct DB access. Verify separate protection for uploaded files.
2. Create one manual baseline snapshot and check that the backup finishes. Enable daily, weekly and monthly schedules. Railway retains these for 6, 27 and 89 days respectively. Review the first scheduled run and costs. A daily snapshot alone can lose roughly a day of writes.
3. Restore the snapshot into a new isolated service. Review staged variables and networking before deploying it. Keep external integrations, consumers, reminders and payment processing disconnected. Verify schema 23, Flyway checksums, pgvector, active knowledge, user and vehicle ownership, balances, purchase identifiers, ledger totals, inspection reports and referenced files using read-only checks. Record elapsed time and remove the test copy after approval.
4. Review a separate PITR window. Confirm a supported Railway Postgres image with a major-version tag and compatible extensions. Test any image transition on a clone first. Enabling PITR redeploys the standalone node. Pause writes and drain in-flight work before the approved restart. Review staged changes, verify the initial base backup and check archive health. Record the first restorable UTC timestamp.
5. Test a timestamp restore into a sibling service. PostgreSQL archives WAL with weekly full and daily differential backups, retaining four full backups for about four weeks. Archive gaps can occur without stopping writes. Check the latest restorable timestamp and archive status after changes and during regular operational reviews. Limit access to the archive credentials on both services.

## Recovery procedure

Freeze writes and consumers, preserve the original database and establish the last safe UTC target. Restore into a new service and run the same validation. Compare post-target purchases, credit movements, reports and notifications with provider records before deciding how to reconcile missing transactions. Obtain explicit approval for cutover, switch all database consumers together and verify readiness before resuming work. Preserve the original for rollback. If transactions have already reached the restored service, reconcile those before any reversal.

Reconfigure schedules and PITR on the restored service. A PITR restore starts without archiving. Disabling PITR on a standalone database deletes its archive after deployment. Keep the original archive until the approved retention decision. An in-place snapshot restore can interrupt service and replace the active volume. Reserve it for a separately approved recovery.

## Incremental cost estimate

Railway charges snapshot-exclusive storage at $0.15 per GB-month. PITR adds $0.015 per GB-month of bucket storage and $0.05 per GB uploaded by the database. Estimate with measured storage and transfer, including full and differential backups. The following are scenarios in USD per month, before credits, taxes and temporary restoration resources.

| Exclusive snapshots | PITR archive | Monthly uploads | Snapshots | PITR | Combined |
| --- | --- | --- | --- | --- | --- |
| 1 GB | 5 GB | 5 GB | $0.15 | $0.33 | $0.48 |
| 5 GB | 20 GB | 20 GB | $0.75 | $1.30 | $2.05 |
| 10 GB | 100 GB | 100 GB | $1.50 | $6.50 | $8.00 |

Measure actual archive growth and egress after the first week and again after four weeks. Add the running cost of each temporary database and its volume for the duration of the drill. Recheck plan limits before approval.

[Railway backups](https://docs.railway.com/volumes/backups) ? [PostgreSQL PITR](https://docs.railway.com/volumes/point-in-time-recovery) ? [Storage bucket billing](https://docs.railway.com/storage-buckets/billing) ? [Usage pricing](https://docs.railway.com/pricing/plans)
