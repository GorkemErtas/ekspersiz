package com.gorkem.vehicle_inspector;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static org.junit.jupiter.api.Assertions.*;

/** Executes the unmodified V19 through Flyway against populated PostgreSQL V18 data. */
@EnabledIfSystemProperty(named="credit.test.jdbc-url",matches="jdbc:postgresql://(127\\.0\\.0\\.1|localhost):[0-9]+/credit_system_test")
class BillingCreditMigrationTest {
    private final CreditWalletPersistenceTest fixture=new CreditWalletPersistenceTest();
    @BeforeEach void schema() throws Exception { fixture.schema(18); }
    @AfterEach void close() { fixture.cleanup(); }
    private Flyway flyway() {
        return Flyway.configure().dataSource(fixture.jdbc.getDataSource()).schemas("credit_wallet_test")
                .defaultSchema("credit_wallet_test").locations("classpath:db/migration")
                .baselineOnMigrate(true).baselineVersion("18").target("19").load();
    }
    @Test void v19PreservesBalancesDebtOwnershipAndReservationsAndIsAppliedOnce() {
        var jdbc=fixture.jdbc;
        jdbc.update("UPDATE credit_wallets SET debt=2 WHERE account_id='user:8001' AND resource='ANALYSIS'");
        jdbc.update("INSERT INTO credit_purchases(transaction_id,product_id,refunded,environment) VALUES ('unknown-old-owner','analysis_1',TRUE,'LEGACY')");
        jdbc.execute("INSERT INTO credit_reservations(token,account_id,user_id,resource,operation_key,request_hash,permanent,periodic,period_start,state,expires_at) SELECT gen_random_uuid(),'user:8001',8001,'ANALYSIS','before-migration',repeat('0',64),0,1,period_start,'RESERVED',CURRENT_TIMESTAMP+INTERVAL '5 minutes' FROM credit_wallets WHERE account_id='user:8001' AND resource='ANALYSIS'");
        var balance=jdbc.queryForMap("SELECT permanent,periodic,debt,period_start,period_end FROM credit_wallets WHERE account_id='user:8001' AND resource='ANALYSIS'");
        var ownership=jdbc.queryForList("SELECT transaction_id,customer_id,account_id,quantity,refunded,environment FROM credit_purchases ORDER BY transaction_id");
        var reservations=jdbc.queryForList("SELECT token,account_id,user_id,resource,permanent,periodic,period_start,state,expires_at FROM credit_reservations");
        assertEquals(1,flyway().migrate().migrationsExecuted);
        assertEquals(balance,jdbc.queryForMap("SELECT permanent,periodic,debt,period_start,period_end FROM credit_wallets WHERE account_id='user:8001' AND resource='ANALYSIS'"));
        assertEquals(ownership,jdbc.queryForList("SELECT transaction_id,customer_id,account_id,quantity,refunded,environment FROM credit_purchases ORDER BY transaction_id"));
        assertEquals(reservations,jdbc.queryForList("SELECT token,account_id,user_id,resource,permanent,periodic,period_start,state,expires_at FROM credit_reservations"));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM credit_subscription_periods",Integer.class));
        assertFalse(jdbc.queryForObject("SELECT attribution_pending FROM credit_purchases WHERE transaction_id='unknown-old-owner'",Boolean.class));
        assertEquals(0,flyway().migrate().migrationsExecuted);
    }
    @Test void failingV19RollsBackItsEarlierSchemaChanges() {
        var jdbc=fixture.jdbc;
        jdbc.execute("CREATE TABLE credit_subscription_periods(conflict_only BIGINT)");
        assertThrows(RuntimeException.class,() -> flyway().migrate());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema='credit_wallet_test' AND ((table_name='billing_subscriptions' AND column_name='store_transaction_id') OR (table_name='credit_purchases' AND column_name='state_revision'))",Integer.class));
        assertEquals(5,jdbc.queryForObject("SELECT permanent FROM credit_wallets WHERE account_id='user:8001' AND resource='ANALYSIS'",Long.class));
    }
}
