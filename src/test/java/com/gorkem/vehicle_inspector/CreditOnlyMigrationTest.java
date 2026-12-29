package com.gorkem.vehicle_inspector;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="credit.test.jdbc-url", matches="jdbc:postgresql://(127\\.0\\.0\\.1|localhost):[0-9]+/credit_system_test")
class CreditOnlyMigrationTest {
    private final CreditWalletPersistenceTest fixture = new CreditWalletPersistenceTest();
    private JdbcTemplate jdbc;
    private Flyway flyway;

    @BeforeEach void prepare() throws Exception {
        fixture.schema(23);
        jdbc = fixture.jdbc;
        jdbc.update("""
            INSERT INTO billing_subscriptions(user_id,product_id,status,auto_renewing,sandbox,last_synced_at,store_transaction_id)
            VALUES (8001,'eksper_pro_monthly','EXPIRED',false,false,now(),'historic-receipt')
            """);
        flyway = Flyway.configure().dataSource(jdbc.getDataSource()).schemas("credit_wallet_test")
                .baselineOnMigrate(true).baselineVersion("23").target("24").load();
    }

    @AfterEach void cleanup() { fixture.cleanup(); }

    @Test void preservesMoneyOwnershipAndHistoricalReceipts() {
        var balances = jdbc.queryForList("SELECT account_id,resource,permanent,debt FROM credit_wallets ORDER BY 1,2");
        var purchases = jdbc.queryForList("SELECT * FROM credit_purchases ORDER BY environment,transaction_id");
        var events = jdbc.queryForList("SELECT * FROM credit_events ORDER BY event_key");
        var vehicles = jdbc.queryForList("SELECT * FROM vehicles ORDER BY id");
        var ledger = jdbc.queryForList("SELECT * FROM analysis_credit_transactions ORDER BY id");
        var cutoff = jdbc.queryForMap("SELECT * FROM credit_subscription_cutover");
        assertEquals(1, flyway.migrate().migrationsExecuted);
        flyway.validate();
        assertEquals(balances, jdbc.queryForList("SELECT account_id,resource,permanent,debt FROM credit_wallets ORDER BY 1,2"));
        assertEquals(purchases, jdbc.queryForList("SELECT * FROM credit_purchases ORDER BY environment,transaction_id"));
        assertEquals(events, jdbc.queryForList("SELECT * FROM credit_events ORDER BY event_key"));
        assertEquals(vehicles, jdbc.queryForList("SELECT * FROM vehicles ORDER BY id"));
        assertEquals(ledger, jdbc.queryForList("SELECT * FROM analysis_credit_transactions ORDER BY id"));
        assertEquals(cutoff, jdbc.queryForMap("SELECT * FROM credit_purchase_cutover"));
        assertEquals("historic-receipt", jdbc.queryForObject("SELECT store_transaction_id FROM retired_billing_receipts", String.class));
        assertNull(jdbc.queryForObject("SELECT to_regclass('credit_wallet_test.billing_subscriptions')", String.class));
        assertEquals(0, flyway.migrate().migrationsExecuted);
        var fresh = fixture.createUser(9001);
        assertEquals(1, fixture.inTx(() -> fixture.service.account(fresh).totalSlots()));
        assertEquals(0, fixture.balance(fresh, "ANALYSIS"));
        assertEquals(0, fixture.balance(fresh, "ASSISTANT"));
    }

    private void blocked() {
        var error = assertThrows(FlywayException.class, flyway::migrate);
        assertTrue(error.getMessage().contains("Credit-only cutover blocked"), error.getMessage());
        assertEquals("23", flyway.info().current().getVersion().getVersion());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM billing_subscriptions", Integer.class));
    }

    @Test void blocksActiveObligations() {
        jdbc.update("UPDATE billing_subscriptions SET status='CANCELLED',current_period_ends_at=now()+interval '1 day'");
        blocked();
    }

    @Test void blocksUnexpiredPurchaseIntentAndPreservesItForReconciliation() {
        jdbc.update("""
            INSERT INTO credit_purchase_intents(id, customer_id, product_id, account_id, created_at, expires_at)
            VALUES(gen_random_uuid(), gen_random_uuid()::text, 'eksper_analysis_1', 'user:8001', now(), now()+interval '30 days')
            """);
        blocked();
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM credit_purchase_intents", Integer.class));
    }

    @Test void blocksPendingAttribution() {
        jdbc.update("UPDATE credit_purchases SET attribution_pending=true");
        blocked();
    }

    @Test void blocksUnspentPeriodicRights() {
        jdbc.update("UPDATE credit_wallets SET periodic=1 WHERE resource='ANALYSIS'");
        blocked();
    }

    @Test void blocksInFlightReservations() {
        jdbc.update("""
            INSERT INTO credit_reservations(token,account_id,user_id,resource,operation_key,request_hash,permanent,periodic,state,expires_at)
            VALUES(gen_random_uuid(),'user:8001',8001,'ANALYSIS','pending','hash',1,0,'RESERVED',now()+interval '10 minutes')
            """);
        blocked();
    }

    @Test void blocksCapacityLoss() {
        jdbc.update("UPDATE credit_wallets SET permanent=0 WHERE resource='SLOT'");
        blocked();
    }
}
