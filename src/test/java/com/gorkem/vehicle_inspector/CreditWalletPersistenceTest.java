package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.entity.User;
import com.gorkem.vehicle_inspector.service.CreditWalletService;
import com.gorkem.vehicle_inspector.service.billing.CreditCatalog;
import com.gorkem.vehicle_inspector.service.billing.BillingSandboxPolicy;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Opt-in, isolated PostgreSQL schema; never runs against the application database. */
@EnabledIfSystemProperty(named="credit.test.jdbc-url",matches="jdbc:postgresql://[^/]+/credit_system_test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CreditWalletPersistenceTest {
    JdbcTemplate jdbc; TransactionTemplate tx; CreditWalletService service;
    User user,other; MutableClock clock=new MutableClock();
    static class MutableClock extends Clock {
        Instant instant=Instant.parse("2026-10-19T10:00:00Z");
        public ZoneId getZone(){return ZoneOffset.UTC;} public Clock withZone(ZoneId z){return this;} public Instant instant(){return instant;}
    }
    <T> T inTx(Supplier<T> action) {return tx.execute(status -> action.get());}
    void run(Runnable action) {tx.executeWithoutResult(status -> action.run());}
    LocalDateTime now(){return LocalDateTime.now(clock);}
    @BeforeAll void schema() throws Exception { schema(24); }
    void schema(int lastVersion) throws Exception {
        String url=System.getProperty("credit.test.jdbc-url");
        var ds=new DriverManagerDataSource(url,System.getProperty("credit.test.username","credit_test"),"");
        var admin=new JdbcTemplate(ds);
        admin.execute("CREATE SCHEMA IF NOT EXISTS credit_wallet_test");
        ds=new DriverManagerDataSource(url+"?currentSchema=credit_wallet_test,public",System.getProperty("credit.test.username","credit_test"),"");
        jdbc=new JdbcTemplate(ds);tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        // V1 is a pg_dump with explicit public names. Rewrite ONLY the isolated test schema.
        for (int n=1;n<=lastVersion;n++) {
            final int version=n;
            Path file;
            try(var paths=Files.list(Path.of("src/main/resources/db/migration"))) {
                file=paths.filter(p -> p.getFileName().toString().startsWith("V"+version+"__")).findFirst().orElseThrow();
            }
            String sql=Files.readString(file).replace("\uFEFF","").replace("public.","credit_wallet_test.");
            // pgvector is unrelated to credits and is not installed in the local Windows cluster.
            sql=sql.replace("CREATE EXTENSION IF NOT EXISTS vector;","").replace("VECTOR(384)","REAL[]")
                    .replaceAll("(?s)CREATE INDEX idx_ai_knowledge_chunks_embedding.*?;","");
            if (version==14) {
                if (lastVersion == 19) {
                    // Exercise the historical V14 allowance backfill only in the V19 fixture.
                    jdbc.execute("INSERT INTO users(id,full_name,email,password,subscription_plan,email_verified,subscription_started_at,subscription_expires_at) VALUES (8001,'Legacy','legacy@example.com','unused','PLUS',TRUE,CURRENT_TIMESTAMP-INTERVAL '3 days',CURRENT_TIMESTAMP+INTERVAL '27 days')");
                } else {
                    jdbc.execute("INSERT INTO users(id,full_name,email,password,subscription_plan,email_verified) VALUES (8001,'Legacy','legacy@example.com','unused','FREE',TRUE)");
                }
                jdbc.execute("INSERT INTO analysis_credit_transactions(user_id,type,amount,product_id,external_transaction_id,created_at) VALUES (8001,'PURCHASE',5,'analysis_10','legacy-transaction',CURRENT_TIMESTAMP)");
                jdbc.execute("INSERT INTO analysis_usages(user_id,started_at) VALUES (8001,CURRENT_TIMESTAMP),(8001,CURRENT_TIMESTAMP)");
                for (int i=0;i<4;i++) jdbc.update("INSERT INTO vehicles(user_id,plate,brand,model,model_year,mileage,archived,primary_vehicle) VALUES (8001,?,'Test','Car',2024,0,FALSE,FALSE)","LEGACY"+i);
            }
            Map<String,Object> walletBefore=Map.of(),purchaseBefore=Map.of();
            if (version==19) {
                jdbc.update("UPDATE credit_wallets SET debt=2 WHERE account_id='user:8001' AND resource='ANALYSIS'");
                walletBefore=jdbc.queryForMap("SELECT permanent,periodic,debt,period_start,period_end FROM credit_wallets WHERE account_id='user:8001' AND resource='ANALYSIS'");
                purchaseBefore=jdbc.queryForMap("SELECT transaction_id,customer_id,account_id,quantity,refunded,environment FROM credit_purchases WHERE transaction_id='legacy-transaction'");
            }
            // Match Flyway's transaction boundary for migrations that acquire table locks.
            String migration = sql;
            run(() -> jdbc.execute(migration));
            if (version==14) {
                assertEquals(5L,jdbc.queryForObject("SELECT permanent FROM credit_wallets WHERE account_id='user:8001' AND resource='ANALYSIS'",Long.class));
                assertEquals(lastVersion == 19 ? 3L : 0L,jdbc.queryForObject("SELECT periodic FROM credit_wallets WHERE account_id='user:8001' AND resource='ANALYSIS'",Long.class));
                assertEquals(3L,jdbc.queryForObject("SELECT permanent FROM credit_wallets WHERE account_id='user:8001' AND resource='SLOT'",Long.class));
                assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM credit_purchases WHERE transaction_id='legacy-transaction'",Integer.class));
                assertEquals(lastVersion == 19 ? 2 : 0,jdbc.queryForObject("SELECT COUNT(*) FROM credit_events WHERE reason='LEGACY_PERIOD'",Integer.class));
            }
            if (version==16) {
                assertEquals(5L,jdbc.queryForObject("SELECT permanent FROM credit_wallets WHERE account_id='user:8001' AND resource='ANALYSIS'",Long.class));
                assertEquals("LEGACY",jdbc.queryForObject("SELECT environment FROM credit_purchases WHERE transaction_id='legacy-transaction'",String.class));
            }
            if (version==19) {
                assertEquals(walletBefore,jdbc.queryForMap("SELECT permanent,periodic,debt,period_start,period_end FROM credit_wallets WHERE account_id='user:8001' AND resource='ANALYSIS'"));
                assertEquals(purchaseBefore,jdbc.queryForMap("SELECT transaction_id,customer_id,account_id,quantity,refunded,environment FROM credit_purchases WHERE transaction_id='legacy-transaction'"));
                assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM credit_subscription_periods",Integer.class));
                assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM billing_subscriptions WHERE store_transaction_id IS NOT NULL",Integer.class));
            }
        }
        service=new CreditWalletService(jdbc,clock);
    }
    @BeforeEach void setup() {
        jdbc.execute("TRUNCATE credit_accounts,users CASCADE");
        clock.instant=Instant.parse("2026-10-19T10:00:00Z");
        // Fixtures below model purchases after the new writer was installed.
        jdbc.update("UPDATE credit_purchase_cutover SET installed_at=?",java.sql.Timestamp.from(clock.instant.minus(Duration.ofDays(31))));
        user=createUser(9001);other=createUser(9002);
        service=new CreditWalletService(jdbc,clock,
                new com.gorkem.vehicle_inspector.service.billing.BillingSandboxPolicy(user.getBillingCustomerId()));
    }
    User createUser(long id) {
        User u=new User("Credit test","credit"+id+"@example.com","unused");
        ReflectionTestUtils.setField(u,"id",id);
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=current_schema() AND table_name='users' AND column_name='subscription_plan')", Boolean.class))) {
            jdbc.update("INSERT INTO users(id,full_name,email,password,subscription_plan,email_verified,billing_customer_id) VALUES (?,?,?,?,'FREE',TRUE,?)", id,"Credit test",u.getEmail(),"unused",u.ensureBillingCustomerId());
            return u;
        }
        jdbc.update("INSERT INTO users(id,full_name,email,password,email_verified,billing_customer_id) VALUES (?,?,?,?,TRUE,?)",id,"Credit test",u.getEmail(),"unused",u.ensureBillingCustomerId());
        return u;
    }
    void buy(User u,String product,String transaction) {
        if (CreditCatalog.find(product)!=null) run(() -> service.preparePurchase(u,product));
        run(() -> service.purchase(u,product,transaction,now(),false));
    }
    long balance(User u,String resource) {return inTx(() -> service.account(u).balances().get(resource).available());}
    CreditWalletService.Reservation reserve(User u,String key) {return inTx(() -> service.reserve(u,"ANALYSIS",key,"same"));}
    @Test void catalogHasExactDiscounts() {
        assertEquals("189.95",CreditCatalog.find("eksper_analysis_5").referencePrice().toString());
        assertEquals("639.84",CreditCatalog.find("eksper_analysis_20").referencePrice().toString());
        assertEquals("159.84",CreditCatalog.find("eksper_assistant_20").referencePrice().toString());
        assertEquals(11, CreditCatalog.products().size());
        assertNull(CreditCatalog.find("eksper_analysis_5_business"));
    }
    @Test void purchasesAreGloballyIdempotentAndIndependent() {
        buy(user,"eksper_analysis_5","a");buy(user,"eksper_analysis_5","a");
        buy(other,"eksper_analysis_5","a");buy(user,"eksper_assistant_10","b");
        assertEquals(5,balance(user,"ANALYSIS"));assertEquals(10,balance(user,"ASSISTANT"));assertEquals(0,balance(other,"ANALYSIS"));
    }
    @Test void onlyTheOwnerCanCompleteReleaseOrReadAReservation() {
        buy(user,"eksper_analysis_1","private");
        var token=reserve(user,"key").token();
        assertFalse(inTx(() -> service.reservationActive(other,token)));
        run(() -> service.release(other,token));
        assertTrue(inTx(() -> service.reservationActive(user,token)));
        assertThrows(IllegalStateException.class,() -> run(() -> service.complete(other,token)));
        run(() -> service.completeWithResponse(user,token,"private result"));
        assertThrows(org.springframework.dao.EmptyResultDataAccessException.class,
                () -> inTx(() -> service.response(other,token)));
        assertEquals("private result",inTx(() -> service.response(user,token)));
        assertEquals(0,balance(user,"ANALYSIS"));
        assertEquals(0,balance(other,"ANALYSIS"));
    }
    @Test void reservationReleaseExpiryAndStaleCompletion() {
        buy(user,"eksper_analysis_1","a");var first=reserve(user,"first");assertEquals(0,balance(user,"ANALYSIS"));
        run(() -> service.release(user,first.token()));assertEquals(1,balance(user,"ANALYSIS"));
        var second=reserve(user,"second");clock.instant=clock.instant.plusSeconds(601);
        assertEquals(1,balance(user,"ANALYSIS"));assertThrows(IllegalStateException.class,() -> run(() -> service.complete(user,second.token())));
        var third=reserve(user,"third");run(() -> service.complete(user,third.token()));run(() -> service.complete(user,third.token()));
        assertTrue(reserve(user,"third").completed());assertEquals(0,balance(user,"ANALYSIS"));
    }
    @Test void refundBeforePurchaseAndRefundDebt() {
        run(() -> service.purchase(user,"eksper_analysis_1","before",now(),true));
        buy(user,"eksper_analysis_1","before");assertEquals(0,balance(user,"ANALYSIS"));
        buy(user,"eksper_analysis_1","spent");var r=reserve(user,"spent");run(() -> service.complete(user,r.token()));
        run(() -> service.purchase(user,"eksper_analysis_1","spent",now(),true));
        buy(user,"eksper_analysis_5","new");assertEquals(4,balance(user,"ANALYSIS"));
    }
    @Test void delayedStorePurchaseIsAttributedWithinThirtyDaysOnly() {
        run(() -> service.preparePurchase(user,"eksper_analysis_5"));
        clock.instant=clock.instant.plus(Duration.ofDays(4));
        run(() -> service.purchase(user,"eksper_analysis_5","pending-four-days",now(),false));
        run(() -> service.purchase(user,"eksper_analysis_5","pending-four-days",now(),false));
        assertTrue(service.purchaseConfirmed(user,"pending-four-days"));
        assertEquals(5,balance(user,"ANALYSIS"));

        run(() -> service.preparePurchase(other,"eksper_assistant_1"));
        clock.instant=clock.instant.plus(Duration.ofDays(31));
        run(() -> service.purchase(other,"eksper_assistant_1","outside-window",now(),false));
        assertFalse(service.purchaseConfirmed(other,"outside-window"));
        assertEquals(0,balance(other,"ASSISTANT"));
    }
    @Test void welcomeCannotBeRepeatedByAccountDeviceOrDeletedEmail() {
        run(() -> service.grantWelcome(user,"device-a","identity-a"));
        run(() -> service.grantWelcome(user,"device-b","identity-a"));
        run(() -> service.grantWelcome(other,"device-a","identity-b"));
        assertEquals(1,balance(user,"ANALYSIS"));assertEquals(2,balance(user,"ASSISTANT"));assertEquals(0,balance(other,"ANALYSIS"));
        jdbc.update("DELETE FROM users WHERE id=?",user.getId());
        run(() -> service.grantWelcome(other,"device-c","identity-a"));assertEquals(0,balance(other,"ANALYSIS"));
    }
    @Test void personalSandboxConsumablesHaveAFiniteBudgetAndRefundsCannotResetIt() {
        buy(user,"eksper_analysis_5","paid-before-test");
        run(() -> service.preparePurchase(user,"eksper_analysis_20"));
        for(int i=0;i<6;i++) {
            final int transaction=i;
            run(() -> service.purchase(user,"eksper_analysis_20","sandbox-capped:"+transaction,now(),false,true));
        }
        assertEquals(105,balance(user,"ANALYSIS"));
        assertFalse(service.purchaseConfirmed(user,"sandbox-capped:5"));
        run(() -> service.purchase(user,"eksper_analysis_20","sandbox-capped:0",now(),true,true));
        run(() -> service.purchase(user,"eksper_analysis_20","sandbox-refund-bypass",now(),false,true));
        assertEquals(85,balance(user,"ANALYSIS"));
        assertFalse(service.purchaseConfirmed(user,"sandbox-refund-bypass"));
        buy(user,"eksper_analysis_5","real-after-test-limit");
        assertEquals(90,balance(user,"ANALYSIS"));
    }

    @Test void concurrentPersonalSandboxDeliveriesCannotExceedTheBudget() throws Exception {
        run(() -> service.preparePurchase(user,"eksper_analysis_20"));
        run(() -> service.preparePurchase(user,"eksper_analysis_5"));
        for(int i=0;i<7;i++) {
            final int transaction=i;
            run(() -> service.purchase(user,transaction<4?"eksper_analysis_20":"eksper_analysis_5","budget-seed:"+transaction,now(),false,true));
        }
        assertEquals(95,balance(user,"ANALYSIS"));
        var pool=Executors.newFixedThreadPool(2); var gate=new CountDownLatch(1);
        try {
            List<Future<?>> jobs=new ArrayList<>();
            for(int i=0;i<2;i++) { final int transaction=i;
                jobs.add(pool.submit(() -> { gate.await(); run(() -> service.purchase(user,"eksper_analysis_5","budget-race:"+transaction,now(),false,true)); return null; }));
            }
            gate.countDown(); for(var job:jobs) job.get(10,TimeUnit.SECONDS);
            assertEquals(100,balance(user,"ANALYSIS"));
            assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM credit_purchases WHERE transaction_id LIKE 'budget-race:%'",Integer.class));
        } finally { pool.shutdownNow(); }
    }


    @Test void slotsArePermanentAndCheckedInsideCreationTransaction() {
        buy(user,"eksper_slot_1","slot");assertEquals(2,inTx(() -> service.account(user).totalSlots()));
        for(int i=0;i<2;i++){final int index=i;run(() -> {service.validateSlots(user);jdbc.update("INSERT INTO vehicles(user_id,plate,brand,model,model_year,mileage,archived,primary_vehicle) VALUES (?,?,'Test','Car',2024,0,FALSE,FALSE)",user.getId(),"TEST"+index);});}
        assertThrows(IllegalStateException.class,() -> run(() -> service.validateSlots(user)));
        jdbc.update("UPDATE vehicles SET archived=TRUE WHERE plate='TEST0'");run(() -> service.validateSlots(user));
    }
    @AfterAll void cleanup() {if(jdbc!=null)jdbc.execute("DROP SCHEMA credit_wallet_test CASCADE");}

    @Test void simultaneousVehicleCreationCannotExceedLastSlot() throws Exception {
        var pool=Executors.newFixedThreadPool(2);var gate=new CountDownLatch(1);
        try {
            List<Future<Boolean>> results=new ArrayList<>();
            for(int i=0;i<2;i++) {final int index=i;results.add(pool.submit(() -> {
                gate.await();try {run(() -> {service.validateSlots(user);
                    jdbc.update("INSERT INTO vehicles(user_id,plate,brand,model,model_year,mileage,archived,primary_vehicle) VALUES (?,?,'Test','Car',2024,0,FALSE,FALSE)",user.getId(),"RACE"+index);
                });return true;}catch(IllegalStateException full){return false;}
            }));}
            gate.countDown();int successes=0;for(var result:results) if(result.get(10,TimeUnit.SECONDS))successes++;
            assertEquals(1,successes);assertEquals(1,inTx(() -> service.account(user).usedSlots()));
        } finally {pool.shutdownNow();}
    }

    @Test void deletedUserErasesCachedAnswerButPreservesPurchaseAndWelcomeTombstones() {
        buy(user,"eksper_assistant_1","saved");
        var r=inTx(() -> service.reserve(user,"ASSISTANT","question","hash"));
        run(() -> service.completeWithResponse(user,r.token(),"private answer"));
        jdbc.update("DELETE FROM users WHERE id=?",user.getId());
        assertNull(jdbc.queryForObject("SELECT response_json FROM credit_reservations WHERE token=?",String.class,r.token()));
        buy(other,"eksper_assistant_1","saved");assertEquals(0,balance(other,"ASSISTANT"));
    }

    @Test void unattributedRestoreCannotGrantOrBlockOtherPurchases() {
        run(() -> service.purchase(other,"eksper_analysis_5","unattributed",now(),false));
        assertFalse(service.purchaseConfirmed(other,"unattributed"));
        assertEquals(0,balance(other,"ANALYSIS"));
        buy(other,"eksper_analysis_1","valid");assertEquals(1,balance(other,"ANALYSIS"));
    }

    @Test void sandboxCreditsCanBeSpentAndRefundedExactlyOnceWithoutTouchingProductionCollision() {
        buy(other,"eksper_analysis_5","same-id");
        run(() -> service.preparePurchase(user,"eksper_analysis_5"));
        run(() -> service.purchase(user,"eksper_analysis_5","same-id",now(),false,true));
        run(() -> service.purchase(user,"eksper_analysis_5","same-id",now(),false,true));
        assertEquals(5,balance(user,"ANALYSIS"));
        assertTrue(service.purchaseConfirmed(user,"same-id"));
        var r=reserve(user,"use-sandbox");run(() -> service.complete(user,r.token()));
        assertEquals(4,balance(user,"ANALYSIS"));
        // Revocation must not block a verified refund of an already delivered purchase.
        service=new CreditWalletService(jdbc,clock);
        run(() -> service.purchase(null,"eksper_analysis_5","same-id",now(),true,true));
        run(() -> service.purchase(null,"eksper_analysis_5","same-id",now(),true,true));
        assertEquals(0,balance(user,"ANALYSIS"));
        assertEquals(1,inTx(() -> service.account(user).balances().get("ANALYSIS").debt()));
        assertEquals(5,balance(other,"ANALYSIS"));
        assertFalse(service.purchaseConfirmed(user,"same-id"));
        assertTrue(service.purchaseConfirmed(other,"same-id"));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM credit_purchases WHERE transaction_id='same-id'",Integer.class));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM credit_events WHERE event_key='refund:SANDBOX:same-id'",Integer.class));
    }

    @Test void sandboxAuthorizationCannotBeBypassedAtWalletOrFundRetiredProducts() {
        run(() -> service.preparePurchase(other,"eksper_analysis_5"));
        run(() -> service.purchase(other,"eksper_analysis_5","unauthorized",now(),false,true));
        assertThrows(IllegalArgumentException.class, () -> run(() -> service.preparePurchase(user,"eksper_analysis_5_business")));
        run(() -> service.purchase(user,"eksper_analysis_5_business","shared",now(),false,true));
        assertEquals(0,balance(other,"ANALYSIS"));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM credit_purchases",Integer.class));
    }

    @Test void sandboxRefundBeforePurchaseCannotPoisonProductionOrBeRegranted() {
        run(() -> service.purchase(null,"eksper_analysis_5","early-refund",now(),true,true));
        buy(user,"eksper_analysis_5","early-refund");
        run(() -> service.purchase(user,"eksper_analysis_5","early-refund",now(),false,true));
        assertEquals(5,balance(user,"ANALYSIS"));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM credit_purchases WHERE transaction_id='early-refund'",Integer.class));
    }

    @Test void historicalUnclassifiedPurchaseIsNeverRegrantedOrRefundedBySandbox() {
        buy(user,"eksper_analysis_5","historical");
        jdbc.update("UPDATE credit_purchases SET environment='LEGACY' WHERE transaction_id='historical'");
        run(() -> service.purchase(user,"eksper_analysis_5","historical",now(),false,true));
        run(() -> service.purchase(user,"eksper_analysis_5","historical",now(),true,true));
        buy(user,"eksper_analysis_5","historical");
        assertEquals(5,balance(user,"ANALYSIS"));
        run(() -> service.purchase(user,"eksper_analysis_5","historical",now(),true,false));
        assertEquals(0,balance(user,"ANALYSIS"));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM credit_purchases WHERE transaction_id='historical'",Integer.class));
    }

    @Test void concurrentSandboxReplayHasOneOwnerAndOneGrant() throws Exception {
        var policy=new com.gorkem.vehicle_inspector.service.billing.BillingSandboxPolicy(user.getBillingCustomerId()+","+other.getBillingCustomerId());
        service=new CreditWalletService(jdbc,clock,policy);
        run(() -> service.preparePurchase(user,"eksper_analysis_5"));
        run(() -> service.preparePurchase(other,"eksper_analysis_5"));
        var pool=Executors.newFixedThreadPool(4);var gate=new CountDownLatch(1);
        try {
            List<Future<?>> results=new ArrayList<>();
            for (User actor:List.of(user,other,user,other)) results.add(pool.submit(() -> {
                gate.await();run(() -> service.purchase(actor,"eksper_analysis_5","race",now(),false,true));return null;
            }));
            gate.countDown();for(var result:results) result.get(10,TimeUnit.SECONDS);
            assertEquals(5,balance(user,"ANALYSIS")+balance(other,"ANALYSIS"));
            assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM credit_purchases WHERE transaction_id='race'",Integer.class));
        } finally {pool.shutdownNow();}
    }

    @Test void authenticatedWebhookAndRevenueCatReconciliationRecoverOldPurchaseWithoutDoubleGrant() {
        var users=mock(com.gorkem.vehicle_inspector.repository.UserRepository.class);
        when(users.findByEmail(user.getEmail())).thenReturn(Optional.of(user));
        when(users.findByEmailForUpdate(user.getEmail())).thenReturn(Optional.of(user));
        when(users.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(users.findByBillingCustomerId(user.getBillingCustomerId())).thenReturn(Optional.of(user));
        when(users.findByBillingCustomerIdForUpdate(user.getBillingCustomerId())).thenReturn(Optional.of(user));
        var events=mock(com.gorkem.vehicle_inspector.repository.BillingWebhookEventRepository.class);
        when(events.existsByProviderEventIdAndEnvironmentIn(anyString(),any())).thenAnswer(call -> {
            Collection<String> environments=call.getArgument(1);
            return jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM billing_webhook_events WHERE provider_event_id=? AND environment IN (?,?))",
                    Boolean.class,call.getArgument(0),environments.toArray()[0],environments.toArray()[1]);
        });
        when(events.save(any())).thenAnswer(call -> {
            Object event=call.getArgument(0);
            jdbc.update("INSERT INTO billing_webhook_events(provider_event_id,event_type,app_user_id,processed_at,environment) VALUES (?,?,?,?,?)",
                    ReflectionTestUtils.getField(event,"providerEventId"),ReflectionTestUtils.getField(event,"eventType"),
                    ReflectionTestUtils.getField(event,"appUserId"),now(),ReflectionTestUtils.getField(event,"environment"));
            return event;
        });
        var http=mock(org.springframework.web.client.RestTemplate.class);
        var response=new tools.jackson.databind.ObjectMapper().readTree("""
                {"request_date":"2026-11-29T10:00:00Z","subscriber":{"non_subscriptions":{"eksper_analysis_5":[
                {"id":"internal-rc-id","store_transaction_id":"recovered-order","is_sandbox":true,
                "store":"play_store","purchase_date":"2026-10-19T10:00:00Z"}]}}}
                """);
        when(http.exchange(anyString(),eq(org.springframework.http.HttpMethod.GET),any(org.springframework.http.HttpEntity.class),
                eq(tools.jackson.databind.JsonNode.class),eq(user.getBillingCustomerId())))
                .thenAnswer(i -> org.springframework.http.ResponseEntity.ok(new tools.jackson.databind.ObjectMapper().readTree(
                        response.toString().replace("2026-11-29T10:00:00Z",clock.instant.toString()))));
        var billing=new com.gorkem.vehicle_inspector.service.BillingService(users,events,
                new com.gorkem.vehicle_inspector.client.RevenueCatClient(http,"https://api.revenuecat.com/v1","server-secret"),
                new com.gorkem.vehicle_inspector.service.billing.RevenueCatWebhookVerifier("webhook-secret","",clock),
                new com.fasterxml.jackson.databind.ObjectMapper(),clock);
        ReflectionTestUtils.setField(billing,"creditWallets",service);
        BillingTestSupport.persistence(billing,tx.getTransactionManager(),jdbc);
        var purchaseStates=mock(com.gorkem.vehicle_inspector.client.RevenueCatPurchaseStateClient.class);
        when(purchaseStates.currentState(any())).thenReturn(com.gorkem.vehicle_inspector.client.RevenueCatPurchaseStateClient.State.OWNED);
        ReflectionTestUtils.setField(billing,"purchaseStates",purchaseStates);
        run(() -> service.preparePurchase(user,"eksper_analysis_5"));
        // Before authorization the provider purchase is real, but no credit is delivered.
        billing.sync(user.getEmail());assertEquals(0,balance(user,"ANALYSIS"));
        ReflectionTestUtils.setField(billing,"sandboxPolicy",
                new com.gorkem.vehicle_inspector.service.billing.BillingSandboxPolicy(user.getBillingCustomerId()));
        // A long-delayed sync uses the verified purchase time, not today's date or a new intent.
        clock.instant=clock.instant.plus(Duration.ofDays(40));
        billing.sync(user.getEmail());
        billing.sync(user.getEmail());
        assertEquals(5,balance(user,"ANALYSIS"));assertTrue(service.purchaseConfirmed(user,"recovered-order"));
        String webhook="""
                {"event":{"id":"recovered-event","environment":"SANDBOX","type":"NON_RENEWING_PURCHASE",
                "app_user_id":"%s","product_id":"eksper_analysis_5","transaction_id":"recovered-order",
                "purchased_at_ms":1792404000000}}
                """.formatted(user.getBillingCustomerId());
        assertThrows(com.gorkem.vehicle_inspector.exception.InvalidBillingWebhookException.class,
                () -> billing.processRevenueCatWebhook("forged",null,webhook));
        billing.processRevenueCatWebhook("webhook-secret",null,webhook);
        billing.processRevenueCatWebhook("webhook-secret",null,webhook);
        assertEquals(5,balance(user,"ANALYSIS"));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM credit_events WHERE event_key='purchase:SANDBOX:recovered-order'",Integer.class));
        assertEquals("SANDBOX",jdbc.queryForObject("SELECT environment FROM billing_webhook_events WHERE provider_event_id='recovered-event'",String.class));
        // Identical provider IDs in different environments are distinct at the PostgreSQL boundary.
        jdbc.update("INSERT INTO billing_webhook_events(provider_event_id,event_type,processed_at,environment) VALUES ('recovered-event','TEST',?,'PRODUCTION')",now());
    }
}
