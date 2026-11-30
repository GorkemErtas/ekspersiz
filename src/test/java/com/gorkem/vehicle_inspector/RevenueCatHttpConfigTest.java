package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.config.RevenueCatHttpConfig;
import com.gorkem.vehicle_inspector.service.billing.BillingReconciliationStore;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.client.*;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Only a loopback HTTP server; checks the real pooled JDK transport/interceptor/error handler. */
class RevenueCatHttpConfigTest {
    private HttpServer server;
    private HttpClient client;
    private RestTemplate http;
    private BillingReconciliationStore store;
    private final AtomicInteger calls=new AtomicInteger();
    private java.util.concurrent.ExecutorService serverPool;
    @BeforeEach void setup() throws Exception {
        store=mock(BillingReconciliationStore.class);
        when(store.requestSlot(1000)).thenReturn(true);
        var manager=mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenAnswer(i -> new SimpleTransactionStatus());
        var config=new RevenueCatHttpConfig();client=config.revenueCatHttpClient();
        http=config.revenueCatRestTemplate(store,manager,client);
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
    }
    private String url() { return "http://127.0.0.1:"+server.getAddress().getPort()+"/"; }
    private void respond(java.util.function.IntUnaryOperator status) {
        server.createContext("/",exchange -> {
            int code=status.applyAsInt(calls.incrementAndGet());
            if(code==429) exchange.getResponseHeaders().set("Retry-After","120");
            exchange.sendResponseHeaders(code,0);exchange.getResponseBody().write("{}".getBytes());exchange.close();
        });server.start();
    }
    @AfterEach void close() { server.stop(0);client.close();if(serverPool!=null) serverPool.shutdownNow(); }
    @Test void transientFailureRetriesOnceAndReusesTheClient() {
        respond(n -> n==1?503:200);
        assertEquals("{}",http.getForObject(url(),String.class));assertEquals(2,calls.get());
        verify(store,times(2)).requestSlot(1000);
    }
    @Test void persistentTransientFailureIsBoundedAtTwoAttempts() {
        respond(n -> 502);assertThrows(HttpServerErrorException.class,() -> http.getForObject(url(),String.class));
        assertEquals(2,calls.get());
    }
    @Test void authenticationFailureIsNeverRetried() {
        respond(n -> 401);assertThrows(HttpClientErrorException.class,() -> http.getForObject(url(),String.class));
        assertEquals(1,calls.get());
    }
    @Test void retryAfterCreatesSharedCooldownWithoutSleepingForItsDuration() {
        respond(n -> 429);assertThrows(HttpClientErrorException.class,() -> http.getForObject(url(),String.class));
        assertEquals(1,calls.get());verify(store).cooldown(120);
    }
    @Test void rateLimitDenialNeverOpensAnHttpRequest() {
        when(store.requestSlot(1000)).thenReturn(false);respond(n -> 200);
        assertThrows(ResourceAccessException.class,() -> http.getForObject(url(),String.class));assertEquals(0,calls.get());
        verify(store,times(9)).requestSlot(1000);
    }
    @Test void concurrencyPermitIsHeldUntilTheResponseBodyHasFinished() throws Exception {
        var entered=new java.util.concurrent.CountDownLatch(2);var release=new java.util.concurrent.CountDownLatch(1);
        serverPool=java.util.concurrent.Executors.newFixedThreadPool(2);server.setExecutor(serverPool);
        server.createContext("/",exchange -> {
            exchange.sendResponseHeaders(200,0);exchange.getResponseBody().write('{');exchange.getResponseBody().flush();
            entered.countDown();
            try { release.await(5,java.util.concurrent.TimeUnit.SECONDS); }
            catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            exchange.getResponseBody().write('}');exchange.close();
        });server.start();
        var callers=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var first=callers.submit(() -> http.getForObject(url(),String.class));
            var second=callers.submit(() -> http.getForObject(url(),String.class));
            assertTrue(entered.await(3,java.util.concurrent.TimeUnit.SECONDS));
            assertThrows(ResourceAccessException.class,() -> http.getForObject(url(),String.class));
            release.countDown();assertEquals("{}",first.get(3,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals("{}",second.get(3,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals("{}",http.getForObject(url(),String.class));
        } finally { release.countDown();callers.shutdownNow(); }
    }
}
