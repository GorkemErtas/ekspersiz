# Credit-only rollout and review

## Scope

V24 is a coordinated database contract. The previous server reads and writes the columns it removes. The new server uses one permanent wallet per personal account, one base vehicle slot and purchased permanent slots. The only automatic grant is the existing one-time verified welcome claim. A successful analysis with its report or a completed assistant answer consumes one credit. A failed attempt releases its hold. The assistant abuse lock is independent of paid usage.

The released Android app requires a neutral profile marker and expects an overview with a plan list. Keep the response-only FREE marker and empty list until those clients retire. They confer no rights. Current purchases, restore, refunds and reversals use the existing RevenueCat consumable IDs, authenticated webhook, exact buyer identity, transaction evidence and reconciliation leases. The V19 refund cutoff is renamed in place. Expired financial records move into retired_billing_receipts. User deletion clears the account link on these receipts. Historical purchase, wallet, event, reservation and vehicle records stay in place.

## Merge and cutover checklist

- [ ] Verify the exact branch head, clean diff, full Production gate, mobile and security workflows. Confirm there are no active provider obligations and all 11 consumables use the individual `credits_v1` offering. Retain the signed AAB and verification report. Confirm the highest Play version across tracks and drafts.
- [ ] Verify the RevenueCat project ID and V2 secret on the backend. Give the key only `customer_information:purchases:read`. Use a read-only GET on `/v2/projects/{project_id}/purchases?store_purchase_identifier={id}` with a known test order. Require the exact store, transaction, environment and an unambiguous owned or refunded state. Keep credentials and order identifiers out of logs.
- [ ] Confirm a current recoverable production backup. Rehearse V24 on an isolated restore with no internet-facing endpoints, scheduler, payment credentials or live integrations. Verify the Flyway history, pgvector and `ops/credit-only-preflight.sql`. Compare user IDs, vehicle ownership, balances, debts, purchases, refunds, reservations, intents, ledger, historical receipts and the V19 cutoff before and after. Confirm a second migration run is a no-op.
- [ ] Distinguish the preflight blocker counts from inventory. A correctly attributed individual purchase intent is a time window for a payment, not a credit hold. Preserve its ID, customer, account, SKU and timestamps. The store purchase timestamp decides eligibility, even when delivery arrives after the window. Stop on unsafe intents, active reservations, unresolved attribution or leases. Missing historical sandbox evidence stays unclassified until authoritative provider data is available. Never infer a store, ownership or refund state.
- [ ] Verify versions 62 and 63 against the updated API, including personal checkout, restore and pending payment recovery. Validate the new version on a Play-licensed test device. Rehearse ingestion with source version `credit-only-v24`.
- [ ] Get explicit approval for the merge and rollout. Coordinate the merge with Railway's master deployment triggers. Prevent automatic deployment ahead of maintenance. Confirm the exact approved SHA, maintenance owner and rollback decision point.

## Maintenance and rollout

1. Stop incoming paid operations, backend writers, schedulers and reminder jobs. Drain requests and reconciliation leases. Allow RevenueCat to retry undelivered webhooks. Confirm all V23 processes are stopped and cannot restart. Take a final backup and rerun preflight. Never expire or delete valid purchase intents to clear a gate.
2. Start one V24 backend with Flyway validation enabled. V24 takes exclusive locks and repeats the guards in its transaction. Check the schema history and compare the preflight inventory before opening traffic. Do not run V23 and V24 writers together.
3. Deploy the matched AI image privately. Ingest the reviewed knowledge sources through the existing tooling under `credit-only-v24`. Verify the active documents and embedding dimension. Check backend `/api/v1/health/ready`, AI `/ready`, assistant readiness and vision readiness using the private service network. Keep authentication enabled.
4. Smoke-test sign-in, personal wallet reads, capacity, existing reports, restore, idempotent webhook delivery, authorized vehicle queries, application help and public web routing. Resume traffic and workers only after checks pass.
5. With explicit publishing approval, submit the verified AAB to Internal Testing. Test upgrade, an interrupted payment, restore, refund, account switching and deletion on a licensed test device. Approve a staged production release separately. Keep the minimum supported build unchanged until a later approved decision.
6. Monitor readiness, failed webhooks, reconciliation backlog, duplicate grants, refunds, debt, expired holds, purchase confirmations, assistant errors and Android crashes. Pause rollout on discrepancies and reconcile provider evidence before recovery.

## Recovery

A failed V24 transaction rolls back. After V24 succeeds, stop writes before recovery. Prefer a forward fix after new financial events have arrived. For a restore, use an isolated verified backup, preserve the current database and compare all post-backup payments, refunds, reservations and ledger entries against provider evidence before switching traffic. Only restart V23 against a V23-compatible database. Restore knowledge with the previous source version if needed. See the [database protection plan](../railway-database-protection.md).
