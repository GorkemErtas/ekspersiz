package com.gorkem.vehicle_inspector;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="credit.test.jdbc-url",matches="jdbc:postgresql://(127\\.0\\.0\\.1|localhost):[0-9]+/credit_system_test")
class BillingReconciliationMigrationTest {
    @Test void realFlywayV21PreservesBalancesDebtsAndUnknownHistoricalOwnership() throws Exception {
        var fixture=new CreditWalletPersistenceTest();
        try {
            fixture.schema(20);
            var wallets=fixture.jdbc.queryForList("SELECT * FROM credit_wallets ORDER BY account_id,resource");
            var purchases=fixture.jdbc.queryForList("SELECT transaction_id,customer_id,account_id,quantity,refunded FROM credit_purchases ORDER BY transaction_id");
            var flyway=org.flywaydb.core.Flyway.configure().dataSource(fixture.jdbc.getDataSource())
                    .schemas("credit_wallet_test").baselineOnMigrate(true).baselineVersion("20").target("21").load();
            assertEquals(1,flyway.migrate().migrationsExecuted);flyway.validate();
            assertEquals(wallets,fixture.jdbc.queryForList("SELECT * FROM credit_wallets ORDER BY account_id,resource"));
            assertEquals(purchases,fixture.jdbc.queryForList("SELECT transaction_id,customer_id,account_id,quantity,refunded FROM credit_purchases ORDER BY transaction_id"));
            assertEquals(0,fixture.jdbc.queryForObject("SELECT count(*) FROM credit_purchases WHERE store IS NOT NULL OR store_purchased_at IS NOT NULL",Integer.class));
            assertEquals(0,fixture.jdbc.queryForObject("SELECT count(*) FROM billing_reconciliation",Integer.class));
        } finally { fixture.cleanup(); }
    }
}
