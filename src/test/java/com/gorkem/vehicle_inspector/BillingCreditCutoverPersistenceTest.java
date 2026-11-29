package com.gorkem.vehicle_inspector;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.sql.Timestamp;

import static org.junit.jupiter.api.Assertions.*;

/** Real V20 snapshot and wallet behavior for active customers who had not opened a wallet. */
@EnabledIfSystemProperty(named="credit.test.jdbc-url",matches="jdbc:postgresql://(127\\.0\\.0\\.1|localhost):[0-9]+/credit_system_test")
class BillingCreditCutoverPersistenceTest {
    private final CreditWalletPersistenceTest fixture=new CreditWalletPersistenceTest();
    @BeforeEach void schema() throws Exception {
        fixture.schema(19);
        fixture.jdbc.execute("TRUNCATE credit_accounts,users,business_accounts,credit_subscription_periods CASCADE");
        fixture.clock.instant=fixture.jdbc.queryForObject("SELECT clock_timestamp()",Timestamp.class).toInstant();
        fixture.jdbc.update("UPDATE credit_subscription_cutover SET installed_at=?",Timestamp.from(fixture.clock.instant));
        fixture.user=fixture.createUser(9001); fixture.other=fixture.createUser(9002);
    }
    @AfterEach void close() { fixture.cleanup(); }
    private Flyway flyway() {
        return Flyway.configure().dataSource(fixture.jdbc.getDataSource()).schemas("credit_wallet_test")
                .defaultSchema("credit_wallet_test").locations("classpath:db/migration")
                .baselineOnMigrate(true).baselineVersion("19").target("20").load();
    }
    private void active(com.gorkem.vehicle_inspector.entity.User owner,String plan) {
        fixture.jdbc.update("UPDATE users SET subscription_plan=?,subscription_started_at=?,subscription_expires_at=? WHERE id=?",
                plan,fixture.now().minusDays(3),fixture.now().plusDays(27),owner.getId());
        fixture.jdbc.update("INSERT INTO billing_subscriptions(user_id,product_id,status,store,auto_renewing,sandbox,current_period_started_at,current_period_ends_at,last_synced_at,store_transaction_id,period_purchased_at) VALUES (?,?,'ACTIVE','app_store',TRUE,FALSE,?,?,?,'paid-before-cutover',?)",
                owner.getId(),plan.equals("BUSINESS")?"eksper_business_monthly":"eksper_pro_monthly",
                fixture.now().minusDays(3),fixture.now().plusDays(27),fixture.now(),Timestamp.from(fixture.clock.instant.minusSeconds(3*86400)));
    }
    private long available(com.gorkem.vehicle_inspector.entity.User owner,boolean company) {
        return fixture.inTx(() -> fixture.service.account(owner,company).balances().get("ANALYSIS").available());
    }
    @Test void unallocatedPersonalIncumbentReceivesOneInitialBudgetWithoutChangingPermanentCreditOrDebt() {
        active(fixture.user,"PRO");
        String account="user:"+fixture.user.getId();
        fixture.jdbc.update("INSERT INTO credit_accounts(id,user_id) VALUES (?,?)",account,fixture.user.getId());
        fixture.jdbc.update("INSERT INTO credit_wallets(account_id,resource,permanent,debt) VALUES (?,'ANALYSIS',4,2)",account);
        fixture.jdbc.update("INSERT INTO credit_purchases(transaction_id,customer_id,account_id,product_id,resource,quantity,refunded,environment,state_revision) VALUES ('old-refund',?,?,'eksper_analysis_5','ANALYSIS',5,TRUE,'PRODUCTION',7)",fixture.user.getBillingCustomerId(),account);
        var purchase=fixture.jdbc.queryForMap("SELECT customer_id,account_id,quantity,refunded,state_revision FROM credit_purchases WHERE transaction_id='old-refund'");
        assertEquals(1,flyway().migrate().migrationsExecuted);
        assertEquals(purchase,fixture.jdbc.queryForMap("SELECT customer_id,account_id,quantity,refunded,state_revision FROM credit_purchases WHERE transaction_id='old-refund'"));
        assertNotNull(fixture.jdbc.queryForObject("SELECT state_recorded_at FROM credit_purchases WHERE transaction_id='old-refund'",Timestamp.class));
        assertEquals(0,flyway().migrate().migrationsExecuted);
        assertTrue(fixture.jdbc.queryForObject("SELECT first_allocation FROM credit_subscription_cutover_rights WHERE resource='ANALYSIS'",Boolean.class));
        assertEquals(12,available(fixture.user,false));
        fixture.run(() -> { var r=fixture.service.reserve(fixture.user,false,"ANALYSIS","one","hash"); fixture.service.complete(fixture.user,r.token()); });
        assertEquals(11,available(fixture.user,false)); assertEquals(11,available(fixture.user,false));
        var balance=fixture.inTx(() -> fixture.service.account(fixture.user,false).balances().get("ANALYSIS"));
        assertEquals(4,balance.permanent()); assertEquals(2,balance.debt());
    }
    @Test void activeBusinessCustomerWhoCreatesTheirFirstCompanyAfterCutoverKeepsTheInitialRight() {
        active(fixture.user,"BUSINESS"); flyway().migrate();
        fixture.jdbc.update("INSERT INTO business_accounts(id,company_name,created_at) VALUES (77,'First company',?)",fixture.now());
        fixture.jdbc.update("INSERT INTO business_members(business_account_id,user_id,role,joined_at) VALUES (77,?,'OWNER',?)",fixture.user.getId(),fixture.now());
        assertEquals(100,available(fixture.user,true));
        assertEquals(200,fixture.inTx(() -> fixture.service.account(fixture.user,true).balances().get("ASSISTANT").available()));
        assertEquals(100,available(fixture.user,true));
    }
    @Test void transferBeforeTheInitialClaimStillSharesTheFirstCustomersSingleBudget() {
        active(fixture.user,"PRO"); flyway().migrate(); active(fixture.other,"PRO");
        assertEquals(0,available(fixture.other,false));
        assertEquals(10,available(fixture.user,false));
        fixture.run(() -> { var r=fixture.service.reserve(fixture.user,false,"ANALYSIS","used","hash"); fixture.service.complete(fixture.user,r.token()); });
        assertEquals(9,available(fixture.other,false)); assertEquals(9,available(fixture.user,false));
        assertEquals(10,fixture.jdbc.queryForObject("SELECT allocated FROM credit_subscription_periods WHERE resource='ANALYSIS'",Long.class));
    }
    @Test void anAlreadyIssuedAndFullyConsumedHistoricalPeriodNeverGetsASecondInitialBudget() {
        active(fixture.user,"PRO"); String account="user:"+fixture.user.getId();
        fixture.jdbc.update("INSERT INTO credit_accounts(id,user_id) VALUES (?,?)",account,fixture.user.getId());
        fixture.jdbc.update("INSERT INTO credit_wallets(account_id,resource,periodic,period_start,legacy_period_start,period_end) VALUES (?,'ANALYSIS',0,?,?,?)",
                account,fixture.now().minusDays(3),fixture.now().minusDays(3),fixture.now().plusDays(27));
        flyway().migrate();
        assertFalse(fixture.jdbc.queryForObject("SELECT first_allocation FROM credit_subscription_cutover_rights WHERE resource='ANALYSIS'",Boolean.class));
        assertEquals(0,available(fixture.user,false)); assertEquals(0,available(fixture.user,false));
    }
    @Test void firstUseAfterAHistoricalTransferCannotMintAFullBudgetOverThePreviousOwnersRemainingBank() {
        active(fixture.user,"PRO"); active(fixture.other,"PRO");
        String source="user:"+fixture.other.getId();
        fixture.jdbc.update("INSERT INTO credit_accounts(id,user_id) VALUES (?,?)",source,fixture.other.getId());
        fixture.jdbc.update("INSERT INTO credit_wallets(account_id,resource,periodic,period_start,legacy_period_start,period_end) VALUES (?,'ANALYSIS',4,?,?,?)",
                source,fixture.now().minusDays(3),fixture.now().minusDays(3),fixture.now().plusDays(27));
        flyway().migrate();
        assertThrows(com.gorkem.vehicle_inspector.exception.BillingProviderException.class,() -> available(fixture.user,false));
        assertEquals(0,fixture.jdbc.queryForObject("SELECT count(*) FROM credit_subscription_periods WHERE resource='ANALYSIS'",Integer.class));
        assertEquals(4,available(fixture.other,false));
        assertEquals(4,available(fixture.user,false));
        assertEquals(4,fixture.jdbc.queryForObject("SELECT allocated FROM credit_subscription_periods WHERE resource='ANALYSIS'",Long.class));
    }
    @Test void historicalAllocationLedgerPreventsReallocationEvenWhenTheOldWalletPeriodWasCleared() {
        active(fixture.user,"PRO"); String account="user:"+fixture.user.getId();
        fixture.jdbc.update("INSERT INTO credit_accounts(id,user_id) VALUES (?,?)",account,fixture.user.getId());
        fixture.jdbc.update("INSERT INTO credit_wallets(account_id,resource) VALUES (?,'ANALYSIS')",account);
        fixture.jdbc.update("INSERT INTO credit_events(event_key,account_id,resource,amount,reason) SELECT 'period:' || ? || ':ANALYSIS:' || to_char(?::timestamp,'YYYY-MM-DD\"T\"HH24:MI:SS.US'),?,'ANALYSIS',10,'SUBSCRIPTION'",
                account,fixture.now().minusDays(3),account);
        flyway().migrate();
        assertFalse(fixture.jdbc.queryForObject("SELECT first_allocation FROM credit_subscription_cutover_rights WHERE resource='ANALYSIS'",Boolean.class));
        assertEquals(0,available(fixture.user,false));
    }
    @Test void sandboxEntitlementsAreExcludedFromTheProductionCutoverSnapshot() {
        active(fixture.user,"BUSINESS");
        fixture.jdbc.update("UPDATE billing_subscriptions SET sandbox=TRUE WHERE user_id=?",fixture.user.getId());
        flyway().migrate();
        assertEquals(0,fixture.jdbc.queryForObject("SELECT count(*) FROM credit_subscription_cutover_rights",Integer.class));
    }
    @Test void sandboxMembershipDoesNotEraseAnIndependentPaidPersonalSubscriptionRight() {
        active(fixture.user,"PRO");
        fixture.jdbc.update("INSERT INTO business_accounts(id,company_name,created_at,sandbox) VALUES (77,'Test company',?,TRUE)",fixture.now());
        fixture.jdbc.update("INSERT INTO business_members(business_account_id,user_id,role,joined_at) VALUES (77,?,'MEMBER',?)",fixture.user.getId(),fixture.now());
        flyway().migrate();
        assertTrue(fixture.jdbc.queryForObject("SELECT first_allocation FROM credit_subscription_cutover_rights WHERE resource='ANALYSIS'",Boolean.class));
        assertEquals(10,available(fixture.user,false));
    }
    @Test void v20FailureRollsBackItsSnapshotAndLeavesExistingFinancialRecordsUntouched() {
        active(fixture.user,"PRO");
        fixture.jdbc.execute("ALTER TABLE credit_purchases ADD COLUMN state_recorded_at TIMESTAMP WITH TIME ZONE");
        assertThrows(RuntimeException.class,() -> flyway().migrate());
        assertNull(fixture.jdbc.queryForObject("SELECT to_regclass('credit_wallet_test.credit_subscription_cutover_rights')",String.class));
        assertEquals("PRO",fixture.jdbc.queryForObject("SELECT subscription_plan FROM users WHERE id=?",String.class,fixture.user.getId()));
    }
}
