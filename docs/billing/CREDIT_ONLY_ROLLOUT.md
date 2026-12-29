# Credit-only rollout and review

## Scope

V24 is a coordinated database contract. The previous server reads and writes the columns it removes. The new server uses one permanent wallet per personal account, one base vehicle slot and purchased permanent slots. The only automatic grant is the existing one-time verified welcome claim. A successful analysis with its report or a completed assistant answer consumes one credit. A failed attempt releases its hold. The assistant abuse lock is independent of paid usage.

The released Android app requires a neutral profile marker and expects an overview with a plan list. Keep the response-only FREE marker and empty list until those clients retire. They confer no rights. Current purchases, restore, refunds and reversals use the existing RevenueCat consumable IDs, authenticated webhook, exact buyer identity, transaction evidence and reconciliation leases. The V19 refund cutoff is renamed in place. Expired financial records move into retired_billing_receipts. User deletion clears the account link on these receipts. Historical purchase, wallet, event, reservation and vehicle records stay in place.

## Before any production change

1. Verify Play and RevenueCat product settings and provider records, including any remaining paid periods, grace, refunds and pending payments. Confirm credits_v1 contains only one-time products. Check that the new binary's versionCode exceeds all Play tracks and drafts. Test sign-in, purchase, restore, refund, capacity and deletion on a Play-licensed test device.
2. Run ops/credit-only-preflight.sql against a disposable restored copy first. Record wallet totals by resource, vehicle totals, purchase counts, debts and receipts. Confirm all blocker counts are zero. Investigate every missing store identity; never manufacture ownership or reset a refunded transaction. Verify production REVENUECAT_PROJECT_ID and REVENUECAT_V2_SECRET_API_KEY with an authenticated purchase-state lookup. Confirm backup restoration and rehearse V24 on the copy. Validate the current app and the new app against the upgraded backend. Test upgrades with a pending credit journal. Unsupported older payment entries fail closed and require support review before another payment.
3. Rehearse knowledge ingestion with the new source version credit-only-v24. Verify the active APP_HELP documents, question routing and the privacy boundary for public web queries. Keep prior source versions available for recovery.

## Coordinated release

1. Obtain approval and schedule maintenance. Stop old backend writers, reconciliation workers and incoming paid operations. Drain reservations, pending attribution, purchase intents and workers. Allow the provider to retry webhooks during the window. Take a verified backup. Recheck the preflight and stop on any blocker.
2. Start the new backend alone with Flyway validation enabled. V24 takes exclusive locks and repeats the checks inside its transaction. Do not allow overlapping V23 writers. Compare post-migration totals and archived receipt counts to the preflight. Verify user sign-in, wallet reads, status, readiness and idempotent restore behavior.
3. Ingest the three reviewed sources with the existing AI tooling under credit-only-v24. Verify active source versions and readiness, then check application questions, public web search and authorized personal vehicle queries. Resume traffic and reconciliation. Observe pending proofs and failed webhook deliveries.
4. Release the signed app through an approved Play track after validating the server and device. Do not promote a mobile-only OTA ahead of its backend. Monitor customer support and billing evidence.

A failed V24 transaction rolls back. After a successful migration, an old binary alone cannot roll back the database. Stop writes before any recovery and reconcile all post-backup financial events before restoring or cutting over. Use the separate [database protection plan](../railway-database-protection.md).
