package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.client.*;
import com.gorkem.vehicle_inspector.entity.*;
import com.gorkem.vehicle_inspector.exception.BillingProviderException;
import com.gorkem.vehicle_inspector.service.*;
import com.gorkem.vehicle_inspector.service.billing.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.*;
import javax.sql.DataSource;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real PostgreSQL/JPA transactions; provider boundary is stubbed, never a real payment. */
@EnabledIfSystemProperty(named="credit.test.jdbc-url",matches="jdbc:postgresql://(127\\.0\\.0\\.1|localhost):[0-9]+/credit_system_test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BillingReconciliationPersistenceTest {
    private final CreditWalletPersistenceTest fixture=new CreditWalletPersistenceTest();
    private AnnotationConfigApplicationContext app;
    private JdbcTemplate jdbc;
    private BillingService billing;
    private BillingReconciliationStore store;
    private RevenueCatClient provider;
    private RevenueCatPurchaseStateClient purchases;
    private TransactionTemplate tx;
    @BeforeAll void schema() throws Exception {
        fixture.schema();app=new AnnotationConfigApplicationContext();
        app.registerBean(DataSource.class,() -> fixture.jdbc.getDataSource());
        app.registerBean(Clock.class,() -> fixture.clock);
        app.register(BillingCreditIntegrityPersistenceTest.Config.class);app.refresh();
        jdbc=app.getBean(JdbcTemplate.class);billing=app.getBean(BillingService.class);
        store=app.getBean(BillingReconciliationStore.class);provider=app.getBean(RevenueCatClient.class);
        purchases=app.getBean(RevenueCatPurchaseStateClient.class);
        tx=new TransactionTemplate(app.getBean(PlatformTransactionManager.class));
    }
    @BeforeEach void seed() { fixture.setup();reset(provider,purchases); }
    @AfterAll void close() { if(app!=null)app.close();fixture.cleanup(); }
    private long id() { return fixture.user.getId(); }
    private String email() { return fixture.user.getEmail(); }
    private String customer() { return fixture.user.getBillingCustomerId(); }
    private RevenueCatCustomer snapshot(int second,boolean paid) {
        if (paid) {
            var wallets = app.getBean(CreditWalletService.class);
            wallets.preparePurchase(fixture.user, "eksper_analysis_5");
        }
        return new RevenueCatCustomer(paid ? List.of(new RevenueCatPurchase("eksper_analysis_5",
                "verified-credit",fixture.clock.instant,false,"play_store",false,null,true)) : List.of(),
                fixture.clock.instant.plusSeconds(second));
    }
    private void paid() {
        when(provider.getCustomer(customer())).thenReturn(snapshot(10,true));
        assertEquals("VERIFIED",billing.sync(email()).status().verificationStatus());
    }
    private long balance() { return app.getBean(CreditWalletService.class).account(fixture.user).balances().get("ANALYSIS").available(); }
    @Test void networkHasNoTransactionOrUserLockAndExistingCallerTransactionsAreRejected() {
        when(provider.getCustomer(customer())).thenAnswer(i -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            tx.executeWithoutResult(s -> jdbc.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE NOWAIT",Long.class,id()));
            return snapshot(10,true);
        });
        billing.sync(email());assertEquals(5,balance());
        assertThrows(org.springframework.transaction.IllegalTransactionStateException.class,
                () -> tx.execute(s -> billing.sync(email())));
        verify(provider,times(1)).getCustomer(customer());
    }
    @Test void replicasManualSyncAndSchedulerShareOneCustomerLease() throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        when(provider.getCustomer(customer())).thenAnswer(i -> { entered.countDown();assertTrue(release.await(10,TimeUnit.SECONDS));return snapshot(10,true); });
        var pool=Executors.newSingleThreadExecutor();
        try {
            var first=pool.submit(() -> billing.sync(email()));assertTrue(entered.await(10,TimeUnit.SECONDS));
            assertEquals("BILLING_SYNC_PENDING",billing.sync(email()).status().verificationStatus());
            assertEquals("BILLING_SYNC_PENDING",billing.reconcileScheduled(id()));
            release.countDown();first.get(10,TimeUnit.SECONDS);
            verify(provider,times(1)).getCustomer(customer());assertEquals(5,balance());
        } finally { release.countDown();pool.shutdownNow(); }
    }
    @Test void webhookDuringFetchInvalidatesAnOlderEmptySnapshotWithoutLosingPaidRights() throws Exception {
        paid();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        when(provider.getCustomer(customer())).thenAnswer(i -> { entered.countDown();assertTrue(release.await(10,TimeUnit.SECONDS));return snapshot(20,false); });
        var pool=Executors.newSingleThreadExecutor();
        try {
            var pending=pool.submit(() -> billing.sync(email()));assertTrue(entered.await(10,TimeUnit.SECONDS));
            billing.processRevenueCatWebhook("integrity-test-secret",null,"""
                {"event":{"id":"during-fetch","type":"CANCELLATION","environment":"PRODUCTION",
                  "app_user_id":"%s","product_id":"eksper_analysis_5","transaction_id":"unowned-refund","event_timestamp_ms":%d}}
                """.formatted(customer(),fixture.clock.millis()+15000));
            release.countDown();assertEquals("BILLING_SYNC_PENDING",pending.get(10,TimeUnit.SECONDS).status().verificationStatus());
            assertEquals(5,balance());
        } finally { release.countDown();pool.shutdownNow(); }
    }

    @Test void failedOlderOrUndatedSnapshotsCannotRemovePurchasedCredits() {
        paid();when(provider.getCustomer(customer())).thenThrow(new BillingProviderException("test failure",null));
        assertThrows(BillingProviderException.class,() -> billing.sync(email()));assertEquals(5,balance());
        assertTrue(jdbc.queryForObject("SELECT failure_count>0 AND lease_token IS NULL AND next_attempt_at>clock_timestamp() FROM billing_reconciliation WHERE user_id=?",Boolean.class,id()));
        doReturn(snapshot(5,false)).when(provider).getCustomer(customer());
        assertEquals("BILLING_SYNC_PENDING",billing.sync(email()).status().verificationStatus());assertEquals(5,balance());
        when(provider.getCustomer(customer())).thenReturn(new RevenueCatCustomer(List.of(),null));
        assertEquals("BILLING_SYNC_PENDING",billing.sync(email()).status().verificationStatus());assertEquals(5,balance());
        when(provider.getCustomer(customer())).thenReturn(snapshot(30,false));billing.sync(email());assertEquals(5,balance());
    }
    @Test void expiredLeaseCannotCommitOrReleaseItsReplacementAndExpiredWorkerCanRecover() {
        var first=tx.execute(s -> store.claim(id()));
        jdbc.update("UPDATE billing_reconciliation SET lease_until=clock_timestamp()-INTERVAL '1 second' WHERE user_id=?",id());
        var second=tx.execute(s -> store.claim(id()));assertNotEquals(first.token(),second.token());
        assertFalse(Boolean.TRUE.equals(tx.execute(s -> store.accept(first,fixture.clock.instant))));
        tx.executeWithoutResult(s -> store.failed(first,false));
        assertEquals(second.token(),jdbc.queryForObject("SELECT lease_token FROM billing_reconciliation WHERE user_id=?",UUID.class,id()));
        assertTrue(Boolean.TRUE.equals(tx.execute(s -> store.accept(second,fixture.clock.instant))));
    }
    @Test void freeAndSandboxUsersAreNotAutomaticallyPolledIncludingAfterFailedManualSync() {
        tx.executeWithoutResult(s -> store.discover());assertTrue(store.due(5).isEmpty());
        when(provider.getCustomer(customer())).thenThrow(new BillingProviderException("not configured",null));
        assertThrows(BillingProviderException.class,() -> billing.sync(email()));
        tx.executeWithoutResult(s -> store.discover());assertTrue(store.due(5).isEmpty());
        tx.executeWithoutResult(s -> store.discover());assertTrue(store.due(5).isEmpty());
    }
    @Test void knownPurchaseIsReconciledForRefundAndReversalEvenWhenAbsentFromV1AfterTransfer() {
        var wallets=app.getBean(CreditWalletService.class);
        wallets.preparePurchase(fixture.user,"eksper_analysis_5");
        wallets.purchase(fixture.user,"eksper_analysis_5","missing-v1",fixture.now(),false);
        store.metadata(new RevenueCatPurchase("eksper_analysis_5","missing-v1",fixture.clock.instant,false,"app_store"),false);
        when(provider.getCustomer(customer())).thenReturn(snapshot(20,false));
        when(purchases.currentState(any())).thenAnswer(i -> { assertFalse(TransactionSynchronizationManager.isActualTransactionActive());return RevenueCatPurchaseStateClient.State.REFUNDED; });
        billing.sync(email());assertEquals(0,wallets.account(fixture.user).balances().get("ANALYSIS").available());
        jdbc.update("UPDATE credit_purchases SET state_checked_at=clock_timestamp()-INTERVAL '2 days',state_attempted_at=clock_timestamp()-INTERVAL '2 days' WHERE transaction_id='missing-v1'");
        // v1 can still carry the earlier dated refund; the subsequent exact v2 proof wins.
        when(provider.getCustomer(customer())).thenReturn(new RevenueCatCustomer(List.of(
                new RevenueCatPurchase("eksper_analysis_5","missing-v1",fixture.clock.instant,false,"app_store",true,fixture.clock.instant.plusSeconds(10))),
                fixture.clock.instant.plusSeconds(30)));
        when(purchases.currentState(any())).thenReturn(RevenueCatPurchaseStateClient.State.OWNED);
        billing.sync(email());billing.sync(email());
        assertEquals(5,wallets.account(fixture.user).balances().get("ANALYSIS").available());
        assertEquals(customer(),jdbc.queryForObject("SELECT customer_id FROM credit_purchases WHERE transaction_id='missing-v1'",String.class));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM credit_events WHERE reason='REFUND_REVERSED'",Integer.class));
    }
    @Test void sharedRateGateAdmitsOneReplicaAndPurchaseBatchesMakeProgress() throws Exception {
        jdbc.update("UPDATE billing_provider_rate_limit SET next_request_at='-infinity'");
        var pool=Executors.newFixedThreadPool(4);var gate=new CountDownLatch(1);
        try {
            var jobs=new ArrayList<Future<Boolean>>();
            for(int i=0;i<4;i++) jobs.add(pool.submit(() -> { gate.await();return tx.execute(s -> store.requestSlot(60000)); }));
            gate.countDown();int admitted=0;for(var job:jobs) if(job.get(5,TimeUnit.SECONDS)) admitted++;
            assertEquals(1,admitted);
        } finally { pool.shutdownNow(); }
        var wallets=app.getBean(CreditWalletService.class);
        for(int i=0;i<7;i++) {
            wallets.preparePurchase(fixture.user,"eksper_analysis_5");
            wallets.purchase(fixture.user,"eksper_analysis_5","batch-"+i,fixture.now(),false);
            store.metadata(new RevenueCatPurchase("eksper_analysis_5","batch-"+i,fixture.clock.instant,false,"app_store"),false);
        }
        when(purchases.currentState(any())).thenReturn(RevenueCatPurchaseStateClient.State.REFUNDED);
        for(int i=0;i<3;i++) {
            when(provider.getCustomer(customer())).thenReturn(snapshot(20+i,false));
            billing.sync(email());
            assertEquals(0,jdbc.queryForObject("SELECT failure_count FROM billing_reconciliation WHERE user_id=?",Integer.class,id()));
            if(i<2) assertTrue(jdbc.queryForObject("SELECT next_attempt_at<clock_timestamp()+INTERVAL '2 minutes' FROM billing_reconciliation WHERE user_id=?",Boolean.class,id()));
        }
        verify(purchases,times(7)).currentState(any());
        assertEquals(0,wallets.account(fixture.user).balances().get("ANALYSIS").available());
        assertEquals(7,jdbc.queryForObject("SELECT count(*) FROM credit_purchases WHERE refunded",Integer.class));
    }
    @Test void emailReassignmentDuringFetchCannotApplyAnotherCustomersSnapshot() {
        String originalEmail=email(),originalCustomer=customer();
        when(provider.getCustomer(originalCustomer)).thenAnswer(i -> {
            jdbc.update("UPDATE users SET email='changed@example.com' WHERE id=?",id());
            jdbc.update("UPDATE users SET email=? WHERE id=?",originalEmail,fixture.other.getId());
            return snapshot(10,true);
        });
        var result=billing.sync(originalEmail);
        assertEquals(originalCustomer,result.status().billingCustomerId());assertEquals(5,balance());
        assertEquals(0,app.getBean(CreditWalletService.class).account(fixture.other).balances().get("ANALYSIS").available());
    }
    @Test void environmentlessSandboxTransferDoesNotKeepFreeUsersInProductionPolling() {
        when(provider.getCustomer(customer())).thenReturn(new RevenueCatCustomer(List.of(
                new RevenueCatPurchase("eksper_analysis_5", "sandbox-order",fixture.clock.instant,true,"play_store")),
                fixture.clock.instant.plusSeconds(10)));
        billing.processRevenueCatWebhook("integrity-test-secret",null,"""
                {"event":{"id":"sandbox-transfer","type":"TRANSFER","transferred_to":["%s"]}}
                """.formatted(customer()));
        assertEquals(0,balance());assertTrue(store.due(5).isEmpty());
        verify(provider,times(1)).getCustomer(customer());
    }
    @Test void firstVerifiedRefundIsAtomicEvenWithTheSameTransactionIdInSandbox() {
        var wallets=app.getBean(CreditWalletService.class);
        wallets.preparePurchase(fixture.user,"eksper_analysis_5");
        jdbc.update("INSERT INTO credit_purchases(transaction_id,product_id,environment,refunded) VALUES ('same-id','eksper_analysis_5','SANDBOX',TRUE)");
        for(int second:List.of(20,21)) {
            when(provider.getCustomer(customer())).thenReturn(new RevenueCatCustomer(List.of(
                    new RevenueCatPurchase("eksper_analysis_5","same-id",fixture.clock.instant,false,"app_store",true)),
                    fixture.clock.instant.plusSeconds(second)));
            billing.sync(email());
        }
        assertEquals(0,wallets.account(fixture.user).balances().get("ANALYSIS").available());
        assertTrue(jdbc.queryForObject("SELECT refunded FROM credit_purchases WHERE transaction_id='same-id' AND environment='PRODUCTION'",Boolean.class));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM credit_purchases WHERE environment='SANDBOX' AND account_id IS NOT NULL",Integer.class));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM credit_events WHERE event_key='refund:PRODUCTION:same-id'",Integer.class));
    }
}
