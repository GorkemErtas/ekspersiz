package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.client.*;
import com.gorkem.vehicle_inspector.entity.*;
import com.gorkem.vehicle_inspector.repository.*;
import com.gorkem.vehicle_inspector.service.*;
import com.gorkem.vehicle_inspector.service.billing.*;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.*;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.*;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.RequestContextHolder;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real V1..V19 SQL, JPA repositories and wallet share the same PostgreSQL transaction. */
@EnabledIfSystemProperty(named="credit.test.jdbc-url",matches="jdbc:postgresql://(127\\.0\\.0\\.1|localhost):[0-9]+/credit_system_test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BillingCreditIntegrityPersistenceTest {
    private static final String FIRST="00000000-0000-4000-8000-000000009001";
    private static final String SECOND="00000000-0000-4000-8000-000000009002";
    private final CreditWalletPersistenceTest fixture=new CreditWalletPersistenceTest();
    private AnnotationConfigApplicationContext app;
    private JdbcTemplate jdbc;
    private CreditWalletService wallets;
    private BillingService billing;
    private RevenueCatClient provider;
    private RevenueCatPurchaseStateClient purchaseStates;

    @BeforeAll void schema() throws Exception {
        fixture.schema();
        app=new AnnotationConfigApplicationContext();
        app.registerBean(DataSource.class,() -> fixture.jdbc.getDataSource());
        app.registerBean(Clock.class,() -> fixture.clock);
        app.register(Config.class); app.refresh();
        jdbc=app.getBean(JdbcTemplate.class); wallets=app.getBean(CreditWalletService.class);
        billing=app.getBean(BillingService.class); provider=app.getBean(RevenueCatClient.class);
        purchaseStates=app.getBean(RevenueCatPurchaseStateClient.class);
    }
    @AfterAll void close() { if(app!=null)app.close(); fixture.cleanup(); }
    @BeforeEach void seed() {
        RequestContextHolder.resetRequestAttributes(); fixture.setup(); reset(provider,purchaseStates);
        jdbc.update("DELETE FROM billing_webhook_events");
        ReflectionTestUtils.setField(fixture.user,"billingCustomerId",FIRST);
        ReflectionTestUtils.setField(fixture.other,"billingCustomerId",SECOND);
        jdbc.update("UPDATE users SET billing_customer_id=? WHERE id=?",FIRST,fixture.user.getId());
        jdbc.update("UPDATE users SET billing_customer_id=? WHERE id=?",SECOND,fixture.other.getId());
    }
    @AfterEach void resetRequest() { RequestContextHolder.resetRequestAttributes(); }
    private LocalDateTime now() { return fixture.now(); }
    private User user() { return fixture.user; }
    private User other() { return fixture.other; }
    private long available(User actor,boolean company) { return wallets.account(actor,company).balances().get("ANALYSIS").available(); }
    private void buy(String transaction) {
        wallets.preparePurchase(user(),"eksper_analysis_5");
        wallets.purchase(user(),"eksper_analysis_5",transaction,now(),false);
    }
    private void event(String id,String type,String transaction,User customer,long seconds,boolean sandbox) {
        event(id,type,transaction,customer,seconds,sandbox,"eksper_analysis_5");
    }
    private void event(String id,String type,String transaction,User customer,long seconds,boolean sandbox,String product) {
        billing.processRevenueCatWebhook("integrity-test-secret",null,"""
                {"event":{"id":"%s","type":"%s","environment":"%s","app_user_id":"%s",
                 "product_id":"%s","transaction_id":"%s","purchased_at_ms":%d,"event_timestamp_ms":%d}}
                """.formatted(id,type,sandbox?"SANDBOX":"PRODUCTION",customer.getBillingCustomerId(),product,transaction,
                fixture.clock.millis(),fixture.clock.millis()+seconds*1000));
    }
    static Stream<List<String>> eventOrders() {
        String p="NON_RENEWING_PURCHASE",r="CANCELLATION",v="REFUND_REVERSED";
        return Stream.of(List.of(p,r,v),List.of(p,v,r),List.of(r,p,v),List.of(r,v,p),List.of(v,p,r),List.of(v,r,p));
    }
    @ParameterizedTest @MethodSource("eventOrders")
    void purchaseRefundAndReversalConvergeInEveryOrder(List<String> order) {
        wallets.preparePurchase(user(),"eksper_analysis_5");
        for(String type:order) {
            long seconds=type.equals("CANCELLATION")?10:type.equals("REFUND_REVERSED")?20:0;
            event(type,type,"ordered",user(),seconds,false);
            event(type,type,"ordered",user(),seconds,false);
        }
        assertEquals(5,available(user(),false));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM credit_events WHERE event_key='purchase:PRODUCTION:ordered'",Integer.class));
        assertEquals(FIRST,jdbc.queryForObject("SELECT customer_id FROM credit_purchases WHERE transaction_id='ordered'",String.class));
        verifyNoInteractions(provider);
    }
    @Test void reversalSettlesDebtAndKeepsFirstOwnerAcrossAliasesAndFurtherRefunds() {
        buy("spent");
        for(int i=0;i<3;i++) { var r=wallets.reserve(user(),false,"ANALYSIS","spent:"+i,"hash"); wallets.complete(user(),r.token()); }
        event("refund","CANCELLATION","spent",other(),10,false);
        assertEquals(3,wallets.account(user(),false).balances().get("ANALYSIS").debt());
        event("reverse","REFUND_REVERSED","spent",other(),20,false);
        var balance=wallets.account(user(),false).balances().get("ANALYSIS");
        assertEquals(2,balance.available()); assertEquals(0,balance.debt());
        assertEquals(0,available(other(),false));
        wallets.purchase(user(),"eksper_analysis_5","spent",now(),true); // stale manual snapshot
        event("old-refund","CANCELLATION","spent",other(),10,false);
        assertEquals(2,available(user(),false));
        event("new-refund","CANCELLATION","spent",other(),30,false);
        assertEquals(0,available(user(),false));
        event("new-reverse","REFUND_REVERSED","spent",other(),40,false);
        assertEquals(2,available(user(),false));
        assertEquals(4,jdbc.queryForObject("SELECT state_revision FROM credit_purchases WHERE transaction_id='spent'",Long.class));
    }
    @Test void unknownReversalCannotInventAnOwnerAndSandboxCannotAddressProduction() {
        event("unknown","REFUND_REVERSED","unknown",other(),20,false);
        assertEquals(0,available(other(),false));
        assertNull(jdbc.queryForObject("SELECT account_id FROM credit_purchases WHERE transaction_id='unknown'",String.class));
        buy("real"); event("refund","CANCELLATION","real",user(),10,false);
        event("sandbox-reverse","REFUND_REVERSED","real",user(),20,true);
        assertEquals(0,available(user(),false));
        assertTrue(jdbc.queryForObject("SELECT refunded FROM credit_purchases WHERE transaction_id='real' AND environment='PRODUCTION'",Boolean.class));
    }
    @Test void historicalOwnerlessTombstoneIsNeverAttributedByARestoreOrReversal() {
        jdbc.update("INSERT INTO credit_purchases(transaction_id,product_id,refunded,environment) VALUES ('old-unknown','eksper_analysis_5',TRUE,'PRODUCTION')");
        event("reverse","REFUND_REVERSED","old-unknown",other(),20,false);
        wallets.preparePurchase(other(),"eksper_analysis_5");
        wallets.purchase(other(),"eksper_analysis_5","old-unknown",now(),false);
        assertEquals(0,available(other(),false));
        assertNull(jdbc.queryForObject("SELECT account_id FROM credit_purchases WHERE transaction_id='old-unknown'",String.class));
    }
    @Test void reversalAfterAccountDeletionRestoresOnlyTheOriginalTombstoneWallet() {
        buy("deleted"); event("refund","CANCELLATION","deleted",user(),10,false);
        jdbc.update("DELETE FROM users WHERE id=?",user().getId());
        event("reverse","REFUND_REVERSED","deleted",user(),20,false);
        assertEquals(5,jdbc.queryForObject("SELECT permanent FROM credit_wallets WHERE account_id=? AND resource='ANALYSIS'",Long.class,"user:"+user().getId()));
        assertEquals(FIRST,jdbc.queryForObject("SELECT customer_id FROM credit_purchases WHERE transaction_id='deleted'",String.class));
        assertEquals(0,available(other(),false));
    }
    @Test void reversalWithSameTimestampWinsDeterministicallyAndPreservesHeldCredit() {
        buy("held"); var reservation=wallets.reserve(user(),false,"ANALYSIS","held","hash");
        event("refund","CANCELLATION","held",user(),10,false);
        event("reverse","REFUND_REVERSED","held",user(),10,false);
        event("late-refund","CANCELLATION","held",user(),10,false);
        assertEquals(4,available(user(),false));
        wallets.release(user(),reservation.token()); assertEquals(5,available(user(),false));
    }
    @Test void sandboxReversalCannotResetTheLifetimeDeliveryCounter() {
        wallets.preparePurchase(user(),"eksper_analysis_5");
        event("purchase","NON_RENEWING_PURCHASE","sandbox",user(),0,true);
        event("refund","CANCELLATION","sandbox",user(),10,true);
        event("reverse","REFUND_REVERSED","sandbox",user(),20,true);
        assertEquals(5,available(user(),false));
        assertEquals(5,jdbc.queryForObject("SELECT SUM(quantity) FROM credit_purchases WHERE environment='SANDBOX'",Long.class));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM credit_purchases WHERE environment='PRODUCTION'",Integer.class));
    }
    @Test void refundReversalAndWebhookReceiptRollbackTogether() {
        buy("atomic");
        jdbc.execute("CREATE FUNCTION reject_integrity_event() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'forced audit test failure'; END $$");
        jdbc.execute("CREATE TRIGGER reject_integrity_event BEFORE INSERT ON billing_webhook_events FOR EACH ROW EXECUTE FUNCTION reject_integrity_event()");
        try { assertThrows(RuntimeException.class,() -> event("atomic-refund","CANCELLATION","atomic",user(),10,false)); }
        finally { jdbc.execute("DROP TRIGGER reject_integrity_event ON billing_webhook_events"); jdbc.execute("DROP FUNCTION reject_integrity_event()"); }
        assertEquals(5,available(user(),false));
        assertFalse(jdbc.queryForObject("SELECT refunded FROM credit_purchases WHERE transaction_id='atomic'",Boolean.class));
        event("atomic-refund","CANCELLATION","atomic",user(),10,false);
        assertEquals(0,available(user(),false));
        event("atomic-reverse","REFUND_REVERSED","atomic",user(),20,false);
        assertEquals(5,available(user(),false));
    }
    @Test void concurrentRefundAndReversalAreOrderedByProviderTime() throws Exception {
        buy("concurrent");
        parallel(() -> event("r","CANCELLATION","concurrent",user(),10,false),
                 () -> event("v","REFUND_REVERSED","concurrent",other(),20,false));
        assertEquals(5,available(user(),false));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM billing_webhook_events",Integer.class));
    }
    @Test void datedProviderReconciliationRejectsAnOldRefundButAppliesANewerRefund() {
        buy("dated"); event("refund","CANCELLATION","dated",user(),10,false);
        event("reverse","REFUND_REVERSED","dated",user(),20,false);
        var stale=new RevenueCatPurchase("eksper_analysis_5","dated",fixture.clock.instant,false,"app_store",true,fixture.clock.instant.plusSeconds(10));
        sync(user(),new RevenueCatCustomer(List.of(),List.of(stale),null,FIRST));
        assertEquals(5,available(user(),false));
        var fresh=new RevenueCatPurchase("eksper_analysis_5","dated",fixture.clock.instant,false,"app_store",true,fixture.clock.instant.plusSeconds(30));
        sync(user(),new RevenueCatCustomer(List.of(),List.of(fresh),null,FIRST));
        assertEquals(0,available(user(),false));
        sync(user(),new RevenueCatCustomer(List.of(),List.of(fresh),null,FIRST));
        assertEquals(0,available(user(),false));
        event("new-reverse","REFUND_REVERSED","dated",user(),40,false);
        assertEquals(5,available(user(),false));
    }
    private long snapshotSequence;
    private RevenueCatCustomer receipt(String transaction,Instant start,Instant end,boolean sandbox) {
        return new RevenueCatCustomer(List.of(new RevenueCatSubscription("eksper_business_monthly:monthly",start,end,null,true,false,false,sandbox,"play_store",transaction,"subscription-root")),List.of(),null,FIRST,fixture.clock.instant.plusMillis(++snapshotSequence));
    }
    private RevenueCatCustomer appleReceipt(String transaction,Instant start) {
        return new RevenueCatCustomer(List.of(new RevenueCatSubscription("eksper_business_monthly",start,start.plus(Duration.ofDays(30)),null,true,false,false,false,"app_store",transaction,null)),List.of(),null,FIRST,fixture.clock.instant.plusMillis(++snapshotSequence));
    }
    private void subscriptionEvent(String id,String transaction,String original,User actor,Instant start) {
        billing.processRevenueCatWebhook("integrity-test-secret",null,"""
            {"event":{"id":"%s","type":"RENEWAL","environment":"PRODUCTION","app_user_id":"%s",
             "product_id":"eksper_business_monthly","store":"APP_STORE","transaction_id":"%s",
             "original_transaction_id":"%s","purchased_at_ms":%d}}
            """.formatted(id,actor.getBillingCustomerId(),transaction,original,start.toEpochMilli()));
    }
    @Test void verifiedAppleLineageKeepsOnePaidBudgetAcrossChangedRestoreIdsAndAllocatesANewRenewal() {
        company(user(),77); company(other(),78); var start=fixture.clock.instant;
        when(provider.getCustomer(FIRST)).thenReturn(appleReceipt("apple-paid",start));
        subscriptionEvent("apple-first","apple-paid","apple-root",user(),start);
        for(int i=0;i<3;i++) { var r=wallets.reserve(user(),true,"ANALYSIS","apple:"+i,"hash"); wallets.complete(user(),r.token()); }
        when(provider.getCustomer(SECOND)).thenReturn(appleReceipt("apple-restored",start));
        subscriptionEvent("apple-restore","apple-restored","apple-root",other(),start);
        assertEquals(97,available(user(),true)); assertEquals(97,available(other(),true));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM credit_subscription_periods",Integer.class));
        fixture.clock.instant=start.plus(Duration.ofDays(30));
        when(provider.getCustomer(SECOND)).thenReturn(appleReceipt("apple-renewed",fixture.clock.instant));
        subscriptionEvent("apple-renewal","apple-renewed","apple-root",other(),fixture.clock.instant);
        assertEquals(100,available(other(),true));
        sync(user(),appleReceipt("apple-renewed",fixture.clock.instant)); assertEquals(100,available(user(),true));
        assertEquals(200,jdbc.queryForObject("SELECT sum(allocated) FROM credit_subscription_periods WHERE resource='ANALYSIS'",Long.class));
    }
    @Test void unprovenAppleRestoreIdChangeCannotCreateAnotherBudget() {
        company(user(),77); company(other(),78); var start=fixture.clock.instant;
        sync(user(),appleReceipt("raw-apple-first",start));
        var held=wallets.reserve(user(),true,"ANALYSIS","apple-use","hash"); wallets.complete(user(),held.token());
        assertThrows(com.gorkem.vehicle_inspector.exception.BillingProviderException.class,() -> sync(other(),appleReceipt("raw-apple-restored",start)));
        assertEquals(99,available(user(),true));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM credit_subscription_periods",Integer.class));
        assertEquals("FREE",jdbc.queryForObject("SELECT subscription_plan FROM users WHERE id=?",String.class,other().getId()));
    }
    @Test void distinctVerifiedAppleSubscriptionsAtTheSameInstantKeepIndependentBudgets() {
        company(user(),77); company(other(),78); var start=fixture.clock.instant;
        when(provider.getCustomer(FIRST)).thenReturn(appleReceipt("apple-one",start));
        when(provider.getCustomer(SECOND)).thenReturn(appleReceipt("apple-two",start));
        subscriptionEvent("one","apple-one","original-one",user(),start);
        subscriptionEvent("two","apple-two","original-two",other(),start);
        assertEquals(100,available(user(),true)); assertEquals(100,available(other(),true));
        assertEquals(4,jdbc.queryForObject("SELECT count(*) FROM credit_subscription_periods",Integer.class));
    }
    private RevenueCatCustomer unrefundedSnapshot(String transaction,long seconds) {
        return new RevenueCatCustomer(List.of(),List.of(new RevenueCatPurchase("eksper_analysis_5",transaction,fixture.clock.instant,false,"app_store")),
                null,SECOND,fixture.clock.instant.plusSeconds(seconds));
    }
    @Test void manualSyncRepairsAMissedReversalOnceOnTheFirstOwnerAndRejectsAnOlderSnapshot() {
        when(purchaseStates.currentState(any())).thenReturn(RevenueCatPurchaseStateClient.State.OWNED);
        buy("missed");
        for(int i=0;i<3;i++) { var held=wallets.reserve(user(),false,"ANALYSIS","used:"+i,"hash"); wallets.complete(user(),held.token()); }
        event("refund","CANCELLATION","missed",user(),10,false);
        sync(other(),unrefundedSnapshot("missed",5)); assertEquals(0,available(user(),false));
        sync(other(),unrefundedSnapshot("missed",20)); assertEquals(2,available(user(),false));
        sync(other(),unrefundedSnapshot("missed",20)); assertEquals(2,available(user(),false));
        assertEquals(0,available(other(),false));
        assertEquals(0,wallets.account(user(),false).balances().get("ANALYSIS").debt());
        assertEquals(FIRST,jdbc.queryForObject("SELECT customer_id FROM credit_purchases WHERE transaction_id='missed'",String.class));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM credit_events WHERE reason='REFUND_REVERSED'",Integer.class));
        event("new-refund","CANCELLATION","missed",user(),30,false);
        sync(other(),unrefundedSnapshot("missed",20)); assertEquals(0,available(user(),false));
    }
    @Test void manualSnapshotCannotUndoARefundRecordedWhileTheProviderRequestWasInFlight() throws Exception {
        when(purchaseStates.currentState(any())).thenReturn(RevenueCatPurchaseStateClient.State.OWNED);
        buy("race"); event("refund","CANCELLATION","race",user(),10,false);
        var entered=new CountDownLatch(1); var resume=new CountDownLatch(1);
        when(provider.getCustomer(SECOND)).thenAnswer(call -> {
            entered.countDown(); assertTrue(resume.await(10,TimeUnit.SECONDS)); return unrefundedSnapshot("race",40);
        });
        var pool=Executors.newSingleThreadExecutor();
        try {
            var pending=pool.submit(() -> billing.sync(other().getEmail()));
            assertTrue(entered.await(10,TimeUnit.SECONDS));
            event("new-refund","CANCELLATION","race",user(),30,false);
            resume.countDown(); pending.get(15,TimeUnit.SECONDS);
        } finally { resume.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS)); }
        assertEquals(0,available(user(),false));
        assertTrue(jdbc.queryForObject("SELECT refunded FROM credit_purchases WHERE transaction_id='race'",Boolean.class));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM credit_events WHERE reason='REFUND_REVERSED'",Integer.class));
    }
    @Test void missingV1RefundStateRequiresV2ProofAndAFailedVerificationPreservesTheRefundAndDebt() {
        buy("unknown-state"); event("refund","CANCELLATION","unknown-state",user(),10,false);
        when(purchaseStates.currentState(any())).thenThrow(new com.gorkem.vehicle_inspector.exception.BillingProviderException("unverified",null));
        assertEquals("PURCHASE_RECONCILIATION_PENDING",sync(other(),unrefundedSnapshot("unknown-state",20)).status().verificationStatus());
        assertEquals(0,available(user(),false));
        assertTrue(jdbc.queryForObject("SELECT refunded FROM credit_purchases WHERE transaction_id='unknown-state'",Boolean.class));
        doReturn(RevenueCatPurchaseStateClient.State.REFUNDED).when(purchaseStates).currentState(any());
        sync(other(),unrefundedSnapshot("unknown-state",20)); assertEquals(0,available(user(),false));
        doReturn(RevenueCatPurchaseStateClient.State.OWNED).when(purchaseStates).currentState(any());
        sync(other(),unrefundedSnapshot("unknown-state",30)); assertEquals(5,available(user(),false));
    }
    @Test void undatedCurrentApiSnapshotCannotClearARefund() {
        buy("undated"); event("refund","CANCELLATION","undated",user(),10,false);
        var dated=unrefundedSnapshot("undated",20);
        assertEquals("BILLING_SYNC_PENDING",sync(other(),new RevenueCatCustomer(dated.subscriptions(),dated.purchases(),null,SECOND)).status().verificationStatus());
        assertEquals(0,available(user(),false)); verifyNoInteractions(purchaseStates);
    }
    @Test void apiObservationTimeDoesNotSuppressADelayedRealRefundAndAnOldSnapshotCannotUndoIt() {
        when(purchaseStates.currentState(any())).thenReturn(RevenueCatPurchaseStateClient.State.OWNED);
        buy("provider-order"); event("refund","CANCELLATION","provider-order",user(),10,false);
        sync(other(),unrefundedSnapshot("provider-order",40)); assertEquals(5,available(user(),false));
        event("delayed-refund","CANCELLATION","provider-order",user(),30,false);
        assertEquals(0,available(user(),false));
        sync(other(),unrefundedSnapshot("provider-order",40)); assertEquals(0,available(user(),false));
        sync(other(),unrefundedSnapshot("provider-order",50)); assertEquals(5,available(user(),false));
        event("duplicate-refund","CANCELLATION","provider-order",user(),30,false);
        assertEquals(5,available(user(),false));
    }
    @Test void anUnverifiableOldRefundDoesNotBlockAVerifiedSubscriptionOrANewPaidCreditPurchase() {
        company(user(),77); buy("old-refund"); event("refund","CANCELLATION","old-refund",user(),10,false);
        wallets.preparePurchase(user(),"eksper_analysis_5");
        when(purchaseStates.currentState(any())).thenThrow(new com.gorkem.vehicle_inspector.exception.BillingProviderException("unavailable",null));
        var subscription=receipt("new-paid",fixture.clock.instant,fixture.clock.instant.plus(Duration.ofDays(30)),false);
        var purchases=List.of(new RevenueCatPurchase("eksper_analysis_5","old-refund",fixture.clock.instant,false,"app_store"),
                new RevenueCatPurchase("eksper_analysis_5","new-paid-credits",fixture.clock.instant,false,"app_store"));
        var result=sync(user(),new RevenueCatCustomer(subscription.subscriptions(),purchases,null,FIRST,fixture.clock.instant.plusSeconds(20)));
        assertEquals("PURCHASE_RECONCILIATION_PENDING",result.status().verificationStatus());
        assertEquals(100,available(user(),true)); assertEquals(5,available(user(),false));
        assertTrue(wallets.purchaseConfirmed(user(),"new-paid-credits"));
        assertTrue(jdbc.queryForObject("SELECT refunded FROM credit_purchases WHERE transaction_id='old-refund'",Boolean.class));
    }
    @Test void anUnsupportedHistoricalProductCannotBypassPurchaseValidationDuringReconciliation() {
        buy("unsupported"); event("refund","CANCELLATION","unsupported",user(),10,false);
        jdbc.update("UPDATE credit_purchases SET product_id='unmapped-product' WHERE transaction_id='unsupported'");
        wallets.reconcilePurchase(user(),"unmapped-product","unsupported",now(),false,fixture.clock.instant.plusSeconds(20),Instant.now().plusSeconds(1));
        assertEquals(0,available(user(),false));
        assertTrue(jdbc.queryForObject("SELECT refunded FROM credit_purchases WHERE transaction_id='unsupported'",Boolean.class));
    }
    @Test void webhookAndManualSyncBothUseTheFencedReconciliationPath() {
        buy("manual-only"); event("refund","CANCELLATION","manual-only",user(),10,false);
        var snapshot=unrefundedSnapshot("manual-only",40);
        when(provider.getCustomer(FIRST)).thenReturn(new RevenueCatCustomer(List.of(),snapshot.purchases(),null,FIRST,snapshot.observedAt()));
        billing.processRevenueCatWebhook("integrity-test-secret",null,"""
            {"event":{"id":"sync-signal","type":"RENEWAL","environment":"PRODUCTION","app_user_id":"%s"}}
            """.formatted(FIRST));
        assertEquals(0,available(user(),false)); verify(purchaseStates).currentState(any());
        when(purchaseStates.currentState(any())).thenReturn(RevenueCatPurchaseStateClient.State.OWNED);
        when(provider.getCustomer(FIRST)).thenReturn(unrefundedSnapshot("manual-only",41));
        billing.sync(user().getEmail()); assertEquals(5,available(user(),false));
    }
    private void company(User owner,long id) {
        jdbc.update("DELETE FROM business_members WHERE user_id=?",owner.getId());
        jdbc.update("INSERT INTO business_accounts(id,company_name,created_at) VALUES (?,?,?)",id,"Company "+id,now());
        jdbc.update("INSERT INTO business_members(business_account_id,user_id,role,joined_at) VALUES (?,?,'OWNER',?)",id,owner.getId(),now());
    }
    private com.gorkem.vehicle_inspector.dto.response.BillingOverviewResponse sync(User actor,RevenueCatCustomer receipt) {
        if(receipt.observedAt()==null && !receipt.purchases().stream().anyMatch(p -> p.transactionId().equals("undated")))
            receipt=new RevenueCatCustomer(receipt.subscriptions(),receipt.purchases(),receipt.managementUrl(),receipt.originalAppUserId(),fixture.clock.instant.plusSeconds(35).plusMillis(++snapshotSequence));
        when(provider.getCustomer(actor.getBillingCustomerId())).thenReturn(receipt);
        return billing.sync(actor.getEmail());
    }
    @Test void providerAcceptingAnySandboxCustomerCannotBypassBackendAllowlistOrChangeProductionBudget() {
        company(user(),77);
        var production=receipt("same-store-period",fixture.clock.instant,fixture.clock.instant.plus(Duration.ofDays(30)),false);
        sync(user(),production);
        var used=wallets.reserve(user(),true,"ANALYSIS","production-use","hash"); wallets.complete(user(),used.token());
        String outsider="00000000-0000-4000-8000-000000009003";
        ReflectionTestUtils.setField(other(),"billingCustomerId",outsider);
        jdbc.update("UPDATE users SET billing_customer_id=? WHERE id=?",outsider,other().getId());
        var sandbox=receipt("same-store-period",fixture.clock.instant,fixture.clock.instant.plus(Duration.ofDays(30)),true);
        sync(other(),new RevenueCatCustomer(sandbox.subscriptions(),List.of(),null,outsider));
        wallets.preparePurchase(other(),"eksper_analysis_5");
        event("outsider","NON_RENEWING_PURCHASE","sandbox-outsider",other(),0,true);
        assertEquals("FREE",jdbc.queryForObject("SELECT subscription_plan FROM users WHERE id=?",String.class,other().getId()));
        assertEquals(0,available(other(),false)); assertEquals(99,available(user(),true));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM credit_purchases",Integer.class));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM credit_subscription_periods WHERE environment='PRODUCTION'",Integer.class));
    }
    @Test void sandboxRestoreThroughAnAliasCannotAuthorizeAnotherCompanyOrCreateProductionPeriods() {
        for(var owner:List.of(user(),other())) {
            long id=owner.getId()==user().getId()?77:78;
            jdbc.update("INSERT INTO business_accounts(id,company_name,created_at,sandbox) VALUES (?,?,?,TRUE)",id,"Sandbox "+id,now());
            jdbc.update("INSERT INTO business_members(business_account_id,user_id,role,joined_at) VALUES (?,?,'OWNER',?)",id,owner.getId(),now());
        }
        var sandbox=receipt("sandbox-period",fixture.clock.instant,fixture.clock.instant.plusSeconds(3600),true);
        sync(user(),sandbox); assertEquals(3,available(user(),true));
        var used=wallets.reserve(user(),true,"ANALYSIS","sandbox-use","hash"); wallets.complete(user(),used.token());
        sync(other(),sandbox);
        assertEquals("FREE",jdbc.queryForObject("SELECT subscription_plan FROM users WHERE id=?",String.class,other().getId()));
        assertThrows(com.gorkem.vehicle_inspector.exception.WorkspaceAccessDeniedException.class,() -> wallets.account(other(),true));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM credit_wallets WHERE account_id='business:78' AND periodic>0",Integer.class));
        assertEquals(2,available(user(),true));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM credit_subscription_periods",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM credit_events WHERE reason='SUBSCRIPTION'",Integer.class));
    }
    @Test void transferAndRestoreShareRemainingQuotaAndRenewalAllocatesOnce() {
        company(user(),77); company(other(),78);
        var first=receipt("paid-period-1",fixture.clock.instant,fixture.clock.instant.plus(Duration.ofDays(30)),false);
        sync(user(),first);
        for(int i=0;i<4;i++) { var r=wallets.reserve(user(),true,"ANALYSIS","old:"+i,"hash"); wallets.complete(user(),r.token()); }
        sync(other(),first);
        assertEquals(96,available(other(),true)); assertEquals(96,available(user(),true));
        var r=wallets.reserve(other(),true,"ANALYSIS","restored","hash"); wallets.complete(other(),r.token());
        sync(user(),first); assertEquals(95,available(user(),true));
        fixture.clock.instant=fixture.clock.instant.plus(Duration.ofDays(30));
        var renewed=receipt("paid-period-2",fixture.clock.instant,fixture.clock.instant.plus(Duration.ofDays(30)),false);
        sync(other(),renewed); assertEquals(100,available(other(),true));
        sync(user(),renewed); assertEquals(100,available(user(),true));
        assertEquals(4,jdbc.queryForObject("SELECT count(*) FROM credit_subscription_periods",Integer.class));
    }
    @Test void sharedPeriodBindingAndUserSubscriptionRollbackTogether() {
        company(user(),77);
        var receipt=receipt("atomic-period",fixture.clock.instant,fixture.clock.instant.plus(Duration.ofDays(30)),false);
        jdbc.execute("CREATE FUNCTION reject_period_grant() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.reason='SUBSCRIPTION' THEN RAISE EXCEPTION 'forced period grant failure'; END IF; RETURN NEW; END $$");
        jdbc.execute("CREATE TRIGGER reject_period_grant BEFORE INSERT ON credit_events FOR EACH ROW EXECUTE FUNCTION reject_period_grant()");
        try { assertThrows(RuntimeException.class,() -> sync(user(),receipt)); }
        finally { jdbc.execute("DROP TRIGGER reject_period_grant ON credit_events"); jdbc.execute("DROP FUNCTION reject_period_grant()"); }
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM credit_subscription_periods",Integer.class));
        assertEquals("FREE",jdbc.queryForObject("SELECT subscription_plan FROM users WHERE id=?",String.class,user().getId()));
        sync(user(),receipt); assertEquals(100,available(user(),true));
    }
    @Test void concurrentManualSyncAndForeignRefundReversalKeepConsumableOwnerAndGlobalQuota() throws Exception {
        company(user(),77); company(other(),78);
        var receipt=receipt("shared-period",fixture.clock.instant,fixture.clock.instant.plus(Duration.ofDays(30)),false);
        sync(user(),receipt);
        wallets.preparePurchase(user(),"eksper_analysis_5_business");
        wallets.purchase(user(),"eksper_analysis_5_business","addon",now(),false);
        event("refund","CANCELLATION","addon",user(),10,false,"eksper_analysis_5_business");
        var stale=new RevenueCatCustomer(receipt.subscriptions(),List.of(new RevenueCatPurchase("eksper_analysis_5_business","addon",fixture.clock.instant,false,"play_store",true)),null,FIRST,fixture.clock.instant.plusSeconds(5));
        when(provider.getCustomer(SECOND)).thenReturn(stale);
        parallel(() -> billing.sync(other().getEmail()),
                () -> event("reverse","REFUND_REVERSED","addon",user(),20,false,"eksper_analysis_5_business"));
        assertEquals(105,available(user(),true)); assertEquals(100,available(other(),true));
        assertEquals(FIRST,jdbc.queryForObject("SELECT customer_id FROM credit_purchases WHERE transaction_id='addon'",String.class));
    }
    @Test void missingOptionalIdentityOnTheSameVerifiedPeriodDoesNotEraseItsProof() {
        company(user(),77);
        var receipt=receipt("remembered",fixture.clock.instant,fixture.clock.instant.plus(Duration.ofDays(30)),false);
        sync(user(),receipt);
        var partial=receipt.subscriptions().getFirst();
        sync(user(),new RevenueCatCustomer(List.of(new RevenueCatSubscription(partial.productId(),partial.purchasedAt(),partial.expiresAt(),null,true,false,false,false,"play_store")),List.of(),null,FIRST));
        assertEquals("remembered",jdbc.queryForObject("SELECT store_transaction_id FROM billing_subscriptions WHERE user_id=?",String.class,user().getId()));
        assertEquals(100,available(user(),true));
    }
    @Test void concurrentCustomersCannotAllocateOrConsumeTheSameLastCreditTwice() throws Exception {
        company(user(),77); company(other(),78);
        var receipt=receipt("shared",fixture.clock.instant,fixture.clock.instant.plus(Duration.ofDays(30)),false);
        when(provider.getCustomer(FIRST)).thenReturn(receipt);
        when(provider.getCustomer(SECOND)).thenReturn(receipt);
        parallel(() -> billing.sync(user().getEmail()),() -> billing.sync(other().getEmail()));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM credit_subscription_periods",Integer.class));
        jdbc.update("UPDATE credit_subscription_periods SET remaining=1 WHERE resource='ANALYSIS'");
        var success=new java.util.concurrent.atomic.AtomicInteger();
        parallel(() -> useLast(user(),success),() -> useLast(other(),success));
        assertEquals(1,success.get()); assertEquals(0,available(user(),true)); assertEquals(0,available(other(),true));
    }
    private void useLast(User actor,java.util.concurrent.atomic.AtomicInteger count) {
        try { var r=wallets.reserve(actor,true,"ANALYSIS","last:"+actor.getId(),"hash"); wallets.complete(actor,r.token()); count.incrementAndGet(); }
        catch(com.gorkem.vehicle_inspector.exception.InsufficientAnalysisCreditException exhausted) { /* expected loser */ }
    }
    @Test void reservationExpiryIsRecoveredFromAnotherTransferredAccount() {
        company(user(),77); company(other(),78);
        var receipt=receipt("expiring",fixture.clock.instant,fixture.clock.instant.plus(Duration.ofDays(30)),false);
        sync(user(),receipt);
        var held=wallets.reserve(user(),true,"ANALYSIS","crashed","hash");
        sync(other(),receipt); assertEquals(99,available(other(),true));
        fixture.clock.instant=fixture.clock.instant.plusSeconds(601);
        assertEquals(100,available(other(),true));
        assertThrows(IllegalStateException.class,() -> wallets.complete(user(),held.token()));
        wallets.release(user(),held.token()); assertEquals(100,available(other(),true));
    }
    @Test void graceExtensionPreservesUnspentCreditsAndExpiredReservationReturnsToStoredPeriod() {
        var start=fixture.clock.instant; var expiry=start.plusSeconds(60);
        jdbc.update("UPDATE users SET subscription_plan='PRO',subscription_started_at=?,subscription_expires_at=? WHERE id=?",now(),now().plusSeconds(60),user().getId());
        jdbc.update("INSERT INTO billing_subscriptions(user_id,product_id,status,store,auto_renewing,sandbox,current_period_started_at,current_period_ends_at,last_synced_at,store_transaction_id,period_purchased_at) VALUES (?,'eksper_pro_monthly','ACTIVE','app_store',TRUE,FALSE,?,?,?,'grace',?)",user().getId(),now(),now().plusSeconds(60),now(),Timestamp.from(start));
        assertEquals(10,available(user(),false));
        var used=wallets.reserve(user(),false,"ANALYSIS","used","hash"); wallets.complete(user(),used.token());
        var held=wallets.reserve(user(),false,"ANALYSIS","held","hash");
        fixture.clock.instant=expiry.plusSeconds(1);
        assertEquals(0,available(user(),false));
        wallets.release(user(),held.token());
        assertEquals(9,jdbc.queryForObject("SELECT periodic FROM credit_wallets WHERE account_id=? AND resource='ANALYSIS'",Long.class,"user:"+user().getId()));
        jdbc.update("UPDATE users SET subscription_expires_at=? WHERE id=?",now().plusDays(3),user().getId());
        assertEquals(9,available(user(),false)); assertEquals(9,available(user(),false));
    }
    @Test void historicalIdentityIsAdoptedFromExistingBalanceWithoutNewAllocation() {
        company(user(),77); company(other(),78);
        var start=fixture.clock.instant.minus(Duration.ofDays(3));
        jdbc.update("UPDATE credit_subscription_cutover SET installed_at=?",Timestamp.from(fixture.clock.instant));
        // Existing issued bank, including one reservation already deducted, survives cutover.
        jdbc.update("UPDATE users SET subscription_plan='BUSINESS',subscription_started_at=?,subscription_expires_at=? WHERE id=?",now().minusDays(3),now().plusDays(27),user().getId());
        var account="business:77";
        jdbc.update("INSERT INTO credit_accounts(id,business_id) VALUES (?,77)",account);
        jdbc.update("INSERT INTO credit_wallets(account_id,resource,periodic,period_start,legacy_period_start,period_end) VALUES (?,'ANALYSIS',37,?,?,?)",account,now().minusDays(3),now().minusDays(3),now().plusDays(27));
        var receipt=receipt("historic",start,fixture.clock.instant.plus(Duration.ofDays(27)),false);
        sync(other(),receipt); assertEquals(0,available(other(),true));
        assertFalse(jdbc.queryForObject("SELECT reconciled FROM credit_subscription_periods WHERE resource='ANALYSIS'",Boolean.class));
        sync(user(),receipt); assertEquals(37,available(user(),true)); assertEquals(37,available(other(),true));
        assertTrue(jdbc.queryForObject("SELECT reconciled FROM credit_subscription_periods WHERE resource='ANALYSIS'",Boolean.class));
        sync(user(),receipt); assertEquals(37,available(user(),true));
        assertEquals(37,jdbc.queryForObject("SELECT allocated FROM credit_subscription_periods WHERE resource='ANALYSIS'",Long.class));
    }
    @Test void existingLegacyReservationsAndPermanentDebtSurviveAdoptionAndGrace() {
        jdbc.update("UPDATE credit_subscription_cutover SET installed_at=?",Timestamp.from(fixture.clock.instant.plusSeconds(1)));
        jdbc.update("UPDATE users SET subscription_plan='PRO',subscription_started_at=?,subscription_expires_at=? WHERE id=?",now(),now().plusSeconds(60),user().getId());
        wallets.account(user(),false);
        jdbc.update("UPDATE credit_wallets SET permanent=4,debt=2,periodic=7,period_start=?,legacy_period_start=?,period_end=? WHERE account_id=? AND resource='ANALYSIS'",now(),now(),now().plusSeconds(60),"user:"+user().getId());
        var held=wallets.reserve(user(),false,"ANALYSIS","legacy-held","hash");
        jdbc.update("INSERT INTO billing_subscriptions(user_id,product_id,status,store,auto_renewing,sandbox,last_synced_at,store_transaction_id,period_purchased_at) VALUES (?,'eksper_pro_monthly','ACTIVE','app_store',TRUE,FALSE,?,'legacy-proof',?)",user().getId(),now(),Timestamp.from(fixture.clock.instant));
        assertEquals(8,available(user(),false)); // 4 permanent + 6 periodic - 2 debt
        assertNotNull(jdbc.queryForObject("SELECT subscription_period_key FROM credit_reservations WHERE token=?",String.class,held.token()));
        fixture.clock.instant=fixture.clock.instant.plusSeconds(61);
        assertEquals(2,available(user(),false));
        wallets.release(user(),held.token());
        jdbc.update("UPDATE users SET subscription_expires_at=? WHERE id=?",now().plusDays(1),user().getId());
        assertEquals(9,available(user(),false));
        var balance=wallets.account(user(),false).balances().get("ANALYSIS");
        assertEquals(4,balance.permanent()); assertEquals(2,balance.debt());
    }
    @Test void missingReceiptIdentityDoesNotGrantButLegacyGraceRightsRemain() {
        company(user(),77);
        var incomplete=new RevenueCatCustomer(List.of(new RevenueCatSubscription("eksper_business_monthly:monthly",fixture.clock.instant,fixture.clock.instant.plusSeconds(3600),null,true,false,false,false,"play_store")),List.of(),null,FIRST);
        assertThrows(com.gorkem.vehicle_inspector.exception.BillingProviderException.class,() -> sync(user(),incomplete));
        assertEquals("FREE",jdbc.queryForObject("SELECT subscription_plan FROM users WHERE id=?",String.class,user().getId()));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM credit_subscription_periods",Integer.class));
        jdbc.update("UPDATE users SET subscription_plan='BUSINESS',subscription_started_at=?,subscription_expires_at=? WHERE id=?",now(),now().plusSeconds(3600),user().getId());
        jdbc.update("INSERT INTO credit_accounts(id,business_id) VALUES ('business:77',77)");
        jdbc.update("INSERT INTO credit_wallets(account_id,resource,periodic,period_start,legacy_period_start,period_end) VALUES ('business:77','ANALYSIS',7,?,?,?)",now(),now(),now().plusSeconds(3600));
        assertThrows(com.gorkem.vehicle_inspector.exception.BillingProviderException.class,() -> sync(user(),incomplete));
        assertEquals(7,available(user(),true));
        fixture.clock.instant=fixture.clock.instant.plusSeconds(3601);
        jdbc.update("UPDATE users SET subscription_expires_at=? WHERE id=?",now().plusDays(1),user().getId());
        assertEquals(7,available(user(),true));
    }
    private void parallel(Runnable a,Runnable b) throws Exception {
        var pool=Executors.newFixedThreadPool(2); var gate=new CountDownLatch(1);
        try {
            var first=pool.submit(() -> { gate.await(); a.run(); return true; });
            var second=pool.submit(() -> { gate.await(); b.run(); return true; });
            gate.countDown();
            Exception failure=null;
            for(var result:List.of(first,second)) {
                try { result.get(15,TimeUnit.SECONDS); }
                catch(Exception e) { failure=e; }
            }
            if(failure!=null) throw failure;
        } finally { pool.shutdownNow(); assertTrue(pool.awaitTermination(20,TimeUnit.SECONDS)); }
    }

    @Configuration @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses=UserRepository.class)
    @Import({BillingService.class,CreditWalletService.class,SubscriptionService.class,BusinessBillingPolicy.class,BillingReconciliationStore.class})
    static class Config {
        @Bean static PropertySourcesPlaceholderConfigurer placeholders() { return new PropertySourcesPlaceholderConfigurer(); }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean BillingSandboxPolicy sandboxPolicy() { return new BillingSandboxPolicy(FIRST+","+SECOND); }
        @Bean RevenueCatClient provider() { return mock(RevenueCatClient.class); }
        @Bean RevenueCatPurchaseStateClient purchaseStates() { return mock(RevenueCatPurchaseStateClient.class); }
        @Bean RevenueCatWebhookVerifier webhookVerifier(Clock clock) { return new RevenueCatWebhookVerifier("integrity-test-secret","",clock); }
        @Bean AnalysisCreditService legacyCredits() { return mock(AnalysisCreditService.class); }
        @Bean com.fasterxml.jackson.databind.ObjectMapper json() { return new com.fasterxml.jackson.databind.ObjectMapper(); }
        @Bean LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource source) {
            var factory=new LocalContainerEntityManagerFactoryBean(); factory.setDataSource(source);
            factory.setPackagesToScan(User.class.getPackageName()); factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto","validate")); return factory;
        }
        @Bean PlatformTransactionManager transactionManager(EntityManagerFactory factory,DataSource source) {
            var manager=new JpaTransactionManager(factory); manager.setDataSource(source); return manager;
        }
    }
}
