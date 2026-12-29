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
    private long available(User actor) { return wallets.account(actor).balances().get("ANALYSIS").available(); }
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
        assertEquals(5,available(user()));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM credit_events WHERE event_key='purchase:PRODUCTION:ordered'",Integer.class));
        assertEquals(FIRST,jdbc.queryForObject("SELECT customer_id FROM credit_purchases WHERE transaction_id='ordered'",String.class));
        verifyNoInteractions(provider);
    }
    @Test void reversalSettlesDebtAndKeepsFirstOwnerAcrossAliasesAndFurtherRefunds() {
        buy("spent");
        for(int i=0;i<3;i++) { var r=wallets.reserve(user(),"ANALYSIS","spent:"+i,"hash"); wallets.complete(user(),r.token()); }
        event("refund","CANCELLATION","spent",other(),10,false);
        assertEquals(3,wallets.account(user()).balances().get("ANALYSIS").debt());
        event("reverse","REFUND_REVERSED","spent",other(),20,false);
        var balance=wallets.account(user()).balances().get("ANALYSIS");
        assertEquals(2,balance.available()); assertEquals(0,balance.debt());
        assertEquals(0,available(other()));
        wallets.purchase(user(),"eksper_analysis_5","spent",now(),true); // stale manual snapshot
        event("old-refund","CANCELLATION","spent",other(),10,false);
        assertEquals(2,available(user()));
        event("new-refund","CANCELLATION","spent",other(),30,false);
        assertEquals(0,available(user()));
        event("new-reverse","REFUND_REVERSED","spent",other(),40,false);
        assertEquals(2,available(user()));
        assertEquals(4,jdbc.queryForObject("SELECT state_revision FROM credit_purchases WHERE transaction_id='spent'",Long.class));
    }
    @Test void unknownReversalCannotInventAnOwnerAndSandboxCannotAddressProduction() {
        event("unknown","REFUND_REVERSED","unknown",other(),20,false);
        assertEquals(0,available(other()));
        assertNull(jdbc.queryForObject("SELECT account_id FROM credit_purchases WHERE transaction_id='unknown'",String.class));
        buy("real"); event("refund","CANCELLATION","real",user(),10,false);
        event("sandbox-reverse","REFUND_REVERSED","real",user(),20,true);
        assertEquals(0,available(user()));
        assertTrue(jdbc.queryForObject("SELECT refunded FROM credit_purchases WHERE transaction_id='real' AND environment='PRODUCTION'",Boolean.class));
    }
    @Test void historicalOwnerlessTombstoneIsNeverAttributedByARestoreOrReversal() {
        jdbc.update("INSERT INTO credit_purchases(transaction_id,product_id,refunded,environment) VALUES ('old-unknown','eksper_analysis_5',TRUE,'PRODUCTION')");
        event("reverse","REFUND_REVERSED","old-unknown",other(),20,false);
        wallets.preparePurchase(other(),"eksper_analysis_5");
        wallets.purchase(other(),"eksper_analysis_5","old-unknown",now(),false);
        assertEquals(0,available(other()));
        assertNull(jdbc.queryForObject("SELECT account_id FROM credit_purchases WHERE transaction_id='old-unknown'",String.class));
    }
    @Test void reversalAfterAccountDeletionRestoresOnlyTheOriginalTombstoneWallet() {
        buy("deleted"); event("refund","CANCELLATION","deleted",user(),10,false);
        jdbc.update("DELETE FROM users WHERE id=?",user().getId());
        event("reverse","REFUND_REVERSED","deleted",user(),20,false);
        assertEquals(5,jdbc.queryForObject("SELECT permanent FROM credit_wallets WHERE account_id=? AND resource='ANALYSIS'",Long.class,"user:"+user().getId()));
        assertEquals(FIRST,jdbc.queryForObject("SELECT customer_id FROM credit_purchases WHERE transaction_id='deleted'",String.class));
        assertEquals(0,available(other()));
    }
    @Test void reversalWithSameTimestampWinsDeterministicallyAndPreservesHeldCredit() {
        buy("held"); var reservation=wallets.reserve(user(),"ANALYSIS","held","hash");
        event("refund","CANCELLATION","held",user(),10,false);
        event("reverse","REFUND_REVERSED","held",user(),10,false);
        event("late-refund","CANCELLATION","held",user(),10,false);
        assertEquals(4,available(user()));
        wallets.release(user(),reservation.token()); assertEquals(5,available(user()));
    }
    @Test void sandboxReversalCannotResetTheLifetimeDeliveryCounter() {
        wallets.preparePurchase(user(),"eksper_analysis_5");
        event("purchase","NON_RENEWING_PURCHASE","sandbox",user(),0,true);
        event("refund","CANCELLATION","sandbox",user(),10,true);
        event("reverse","REFUND_REVERSED","sandbox",user(),20,true);
        assertEquals(5,available(user()));
        assertEquals(5,jdbc.queryForObject("SELECT SUM(quantity) FROM credit_purchases WHERE environment='SANDBOX'",Long.class));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM credit_purchases WHERE environment='PRODUCTION'",Integer.class));
    }
    @Test void refundReversalAndWebhookReceiptRollbackTogether() {
        buy("atomic");
        jdbc.execute("CREATE FUNCTION reject_integrity_event() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'forced audit test failure'; END $$");
        jdbc.execute("CREATE TRIGGER reject_integrity_event BEFORE INSERT ON billing_webhook_events FOR EACH ROW EXECUTE FUNCTION reject_integrity_event()");
        try { assertThrows(RuntimeException.class,() -> event("atomic-refund","CANCELLATION","atomic",user(),10,false)); }
        finally { jdbc.execute("DROP TRIGGER reject_integrity_event ON billing_webhook_events"); jdbc.execute("DROP FUNCTION reject_integrity_event()"); }
        assertEquals(5,available(user()));
        assertFalse(jdbc.queryForObject("SELECT refunded FROM credit_purchases WHERE transaction_id='atomic'",Boolean.class));
        event("atomic-refund","CANCELLATION","atomic",user(),10,false);
        assertEquals(0,available(user()));
        event("atomic-reverse","REFUND_REVERSED","atomic",user(),20,false);
        assertEquals(5,available(user()));
    }
    @Test void concurrentRefundAndReversalAreOrderedByProviderTime() throws Exception {
        buy("concurrent");
        parallel(() -> event("r","CANCELLATION","concurrent",user(),10,false),
                 () -> event("v","REFUND_REVERSED","concurrent",other(),20,false));
        assertEquals(5,available(user()));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM billing_webhook_events",Integer.class));
    }
    @Test void datedProviderReconciliationRejectsAnOldRefundButAppliesANewerRefund() {
        buy("dated"); event("refund","CANCELLATION","dated",user(),10,false);
        event("reverse","REFUND_REVERSED","dated",user(),20,false);
        var stale=new RevenueCatPurchase("eksper_analysis_5","dated",fixture.clock.instant,false,"app_store",true,fixture.clock.instant.plusSeconds(10));
        sync(user(),new RevenueCatCustomer(List.of(stale),null));
        assertEquals(5,available(user()));
        var fresh=new RevenueCatPurchase("eksper_analysis_5","dated",fixture.clock.instant,false,"app_store",true,fixture.clock.instant.plusSeconds(30));
        sync(user(),new RevenueCatCustomer(List.of(fresh),null));
        assertEquals(0,available(user()));
        sync(user(),new RevenueCatCustomer(List.of(fresh),null));
        assertEquals(0,available(user()));
        event("new-reverse","REFUND_REVERSED","dated",user(),40,false);
        assertEquals(5,available(user()));
    }
    private long snapshotSequence;
    @Test void retiredProductsAreRecordedWithoutGrantingRights() {
        event("retired","NON_RENEWING_PURCHASE","old",user(),10,false,"eksper_pro_monthly");
        event("retired","NON_RENEWING_PURCHASE","old",user(),10,false,"eksper_pro_monthly");
        assertEquals(0,available(user()));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM billing_webhook_events WHERE provider_event_id='retired'",Integer.class));
        verifyNoInteractions(provider);
    }

    private RevenueCatCustomer unrefundedSnapshot(String transaction,long seconds) {
        return new RevenueCatCustomer(List.of(new RevenueCatPurchase("eksper_analysis_5",transaction,fixture.clock.instant,false,"app_store")),
                fixture.clock.instant.plusSeconds(seconds));
    }
    @Test void manualSyncRepairsAMissedReversalOnceOnTheFirstOwnerAndRejectsAnOlderSnapshot() {
        when(purchaseStates.currentState(any())).thenReturn(RevenueCatPurchaseStateClient.State.OWNED);
        buy("missed");
        for(int i=0;i<3;i++) { var held=wallets.reserve(user(),"ANALYSIS","used:"+i,"hash"); wallets.complete(user(),held.token()); }
        event("refund","CANCELLATION","missed",user(),10,false);
        sync(other(),unrefundedSnapshot("missed",5)); assertEquals(0,available(user()));
        sync(other(),unrefundedSnapshot("missed",20)); assertEquals(2,available(user()));
        sync(other(),unrefundedSnapshot("missed",20)); assertEquals(2,available(user()));
        assertEquals(0,available(other()));
        assertEquals(0,wallets.account(user()).balances().get("ANALYSIS").debt());
        assertEquals(FIRST,jdbc.queryForObject("SELECT customer_id FROM credit_purchases WHERE transaction_id='missed'",String.class));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM credit_events WHERE reason='REFUND_REVERSED'",Integer.class));
        event("new-refund","CANCELLATION","missed",user(),30,false);
        sync(other(),unrefundedSnapshot("missed",20)); assertEquals(0,available(user()));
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
        assertEquals(0,available(user()));
        assertTrue(jdbc.queryForObject("SELECT refunded FROM credit_purchases WHERE transaction_id='race'",Boolean.class));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM credit_events WHERE reason='REFUND_REVERSED'",Integer.class));
    }
    @Test void missingV1RefundStateRequiresV2ProofAndAFailedVerificationPreservesTheRefundAndDebt() {
        buy("unknown-state"); event("refund","CANCELLATION","unknown-state",user(),10,false);
        when(purchaseStates.currentState(any())).thenThrow(new com.gorkem.vehicle_inspector.exception.BillingProviderException("unverified",null));
        assertEquals("PURCHASE_RECONCILIATION_PENDING",sync(other(),unrefundedSnapshot("unknown-state",20)).status().verificationStatus());
        assertEquals(0,available(user()));
        assertTrue(jdbc.queryForObject("SELECT refunded FROM credit_purchases WHERE transaction_id='unknown-state'",Boolean.class));
        doReturn(RevenueCatPurchaseStateClient.State.REFUNDED).when(purchaseStates).currentState(any());
        sync(other(),unrefundedSnapshot("unknown-state",20)); assertEquals(0,available(user()));
        doReturn(RevenueCatPurchaseStateClient.State.OWNED).when(purchaseStates).currentState(any());
        sync(other(),unrefundedSnapshot("unknown-state",30)); assertEquals(5,available(user()));
    }
    @Test void undatedCurrentApiSnapshotCannotClearARefund() {
        buy("undated"); event("refund","CANCELLATION","undated",user(),10,false);
        var dated=unrefundedSnapshot("undated",20);
        assertEquals("BILLING_SYNC_PENDING",sync(other(),new RevenueCatCustomer(dated.purchases(),null)).status().verificationStatus());
        assertEquals(0,available(user())); verifyNoInteractions(purchaseStates);
    }
    @Test void apiObservationTimeDoesNotSuppressADelayedRealRefundAndAnOldSnapshotCannotUndoIt() {
        when(purchaseStates.currentState(any())).thenReturn(RevenueCatPurchaseStateClient.State.OWNED);
        buy("provider-order"); event("refund","CANCELLATION","provider-order",user(),10,false);
        sync(other(),unrefundedSnapshot("provider-order",40)); assertEquals(5,available(user()));
        event("delayed-refund","CANCELLATION","provider-order",user(),30,false);
        assertEquals(0,available(user()));
        sync(other(),unrefundedSnapshot("provider-order",40)); assertEquals(0,available(user()));
        sync(other(),unrefundedSnapshot("provider-order",50)); assertEquals(5,available(user()));
        event("duplicate-refund","CANCELLATION","provider-order",user(),30,false);
        assertEquals(5,available(user()));
    }
    @Test void anUnverifiableOldRefundDoesNotBlockANewPaidCreditPurchase() {
        buy("old-refund"); event("refund","CANCELLATION","old-refund",user(),10,false);
        wallets.preparePurchase(user(),"eksper_analysis_5");
        when(purchaseStates.currentState(any())).thenThrow(new com.gorkem.vehicle_inspector.exception.BillingProviderException("unavailable",null));
        var purchases=List.of(new RevenueCatPurchase("eksper_analysis_5","old-refund",fixture.clock.instant,false,"app_store"),
                new RevenueCatPurchase("eksper_analysis_5","new-paid-credits",fixture.clock.instant,false,"app_store"));
        var result=sync(user(),new RevenueCatCustomer(purchases,fixture.clock.instant.plusSeconds(20)));
        assertEquals("PURCHASE_RECONCILIATION_PENDING",result.status().verificationStatus());
        var balance = wallets.account(user()).balances().get("ANALYSIS");
        assertEquals(5, balance.permanent());
        assertEquals(5, balance.available());
        assertTrue(wallets.purchaseConfirmed(user(),"new-paid-credits"));
        assertTrue(jdbc.queryForObject("SELECT refunded FROM credit_purchases WHERE transaction_id='old-refund'",Boolean.class));
    }
    @Test void anUnsupportedHistoricalProductCannotBypassPurchaseValidationDuringReconciliation() {
        buy("unsupported"); event("refund","CANCELLATION","unsupported",user(),10,false);
        jdbc.update("UPDATE credit_purchases SET product_id='unmapped-product' WHERE transaction_id='unsupported'");
        wallets.reconcilePurchase(user(),"unmapped-product","unsupported",now(),false,fixture.clock.instant.plusSeconds(20),Instant.now().plusSeconds(1));
        assertEquals(0,available(user()));
        assertTrue(jdbc.queryForObject("SELECT refunded FROM credit_purchases WHERE transaction_id='unsupported'",Boolean.class));
    }
    @Test void webhookAndManualSyncBothUseTheFencedReconciliationPath() {
        buy("manual-only"); event("refund","CANCELLATION","manual-only",user(),10,false);
        var snapshot=unrefundedSnapshot("manual-only",40);
        when(provider.getCustomer(FIRST)).thenReturn(snapshot);
        billing.processRevenueCatWebhook("integrity-test-secret",null,"""
            {"event":{"id":"sync-signal","type":"TRANSFER","environment":"PRODUCTION","app_user_id":"%s"}}
            """.formatted(FIRST));
        assertEquals(0,available(user())); verify(purchaseStates).currentState(any());
        when(purchaseStates.currentState(any())).thenReturn(RevenueCatPurchaseStateClient.State.OWNED);
        when(provider.getCustomer(FIRST)).thenReturn(unrefundedSnapshot("manual-only",41));
        billing.sync(user().getEmail()); assertEquals(5,available(user()));
    }
    private com.gorkem.vehicle_inspector.dto.response.BillingOverviewResponse sync(User actor,RevenueCatCustomer receipt) {
        if(receipt.observedAt()==null && !receipt.purchases().stream().anyMatch(p -> p.transactionId().equals("undated")))
            receipt=new RevenueCatCustomer(receipt.purchases(),fixture.clock.instant.plusSeconds(35).plusMillis(++snapshotSequence));
        when(provider.getCustomer(actor.getBillingCustomerId())).thenReturn(receipt);
        return billing.sync(actor.getEmail());
    }
    @Test void providerAcceptingAnySandboxCustomerCannotBypassBackendAllowlistOrChangeProductionBudget() {

        buy("production-credit");
        var used=wallets.reserve(user(),"ANALYSIS","production-use","hash"); wallets.complete(user(),used.token());
        String outsider="00000000-0000-4000-8000-000000009003";
        ReflectionTestUtils.setField(other(),"billingCustomerId",outsider);
        jdbc.update("UPDATE users SET billing_customer_id=? WHERE id=?",outsider,other().getId());
        sync(other(),new RevenueCatCustomer(List.of(new RevenueCatPurchase("eksper_analysis_5",
                "sandbox-outsider",fixture.clock.instant,true,"play_store")),fixture.clock.instant.plusSeconds(5)));
        wallets.preparePurchase(other(),"eksper_analysis_5");
        event("outsider","NON_RENEWING_PURCHASE","sandbox-outsider",other(),0,true);
        assertEquals(0,available(other()));
        assertEquals(4,available(user()));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM credit_purchases WHERE environment='SANDBOX'",Integer.class));
    }
    @Test void concurrentRefundReversalAndRestoreKeepTheFirstOwner() throws Exception {
        buy("addon");
        event("refund","CANCELLATION","addon",user(),10,false);
        when(purchaseStates.currentState(any())).thenReturn(RevenueCatPurchaseStateClient.State.OWNED);
        parallel(() -> sync(other(),unrefundedSnapshot("addon",20)),
                () -> event("reverse","REFUND_REVERSED","addon",user(),30,false));
        assertEquals(5,available(user()));
        assertEquals(0,available(other()));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM credit_events WHERE reason='REFUND_REVERSED'",Integer.class));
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
    @Import({BillingService.class,CreditWalletService.class,BillingReconciliationStore.class})
    static class Config {
        @Bean static PropertySourcesPlaceholderConfigurer placeholders() { return new PropertySourcesPlaceholderConfigurer(); }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean BillingSandboxPolicy sandboxPolicy() { return new BillingSandboxPolicy(FIRST+","+SECOND); }
        @Bean RevenueCatClient provider() { return mock(RevenueCatClient.class); }
        @Bean RevenueCatPurchaseStateClient purchaseStates() { return mock(RevenueCatPurchaseStateClient.class); }
        @Bean RevenueCatWebhookVerifier webhookVerifier(Clock clock) { return new RevenueCatWebhookVerifier("integrity-test-secret","",clock); }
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
