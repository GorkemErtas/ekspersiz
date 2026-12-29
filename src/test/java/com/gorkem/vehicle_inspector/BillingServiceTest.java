package com.gorkem.vehicle_inspector;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gorkem.vehicle_inspector.client.RevenueCatClient;
import com.gorkem.vehicle_inspector.client.RevenueCatCustomer;
import com.gorkem.vehicle_inspector.entity.User;
import com.gorkem.vehicle_inspector.repository.BillingWebhookEventRepository;
import com.gorkem.vehicle_inspector.repository.UserRepository;
import com.gorkem.vehicle_inspector.service.BillingService;
import com.gorkem.vehicle_inspector.service.CreditWalletService;
import com.gorkem.vehicle_inspector.service.billing.RevenueCatWebhookVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BillingServiceTest {

    private static final Clock CLOCK = Clock.fixed(
            Instant.parse("2026-09-16T09:00:00Z"),
            ZoneOffset.UTC
    );

    @Mock private UserRepository users;
    @Mock private BillingWebhookEventRepository webhookEvents;
    @Mock private RevenueCatClient revenueCatClient;
    @Mock private RevenueCatWebhookVerifier webhookVerifier;

    private BillingService service;
    private User user;

    @BeforeEach
    void setUp() {
        user = new User("Test User", "test@example.com", "password");
        ReflectionTestUtils.setField(user, "id", 7L);

        lenient().when(users.findByEmail("test@example.com"))
                .thenReturn(Optional.of(user));
        lenient().when(users.findByEmailForUpdate(anyString())).thenAnswer(i -> users.findByEmail(i.getArgument(0)));
        lenient().when(users.findByIdForUpdate(7L)).thenReturn(Optional.of(user));
        lenient().when(users.findByBillingCustomerIdForUpdate(any())).thenAnswer(i -> users.findByBillingCustomerId(i.getArgument(0)));
        service = new BillingService(
                users,
                webhookEvents,
                revenueCatClient,
                webhookVerifier,
                new ObjectMapper(),
                CLOCK
        );
        BillingTestSupport.unit(service);
        ReflectionTestUtils.setField(service, "billingJdbc", mock(org.springframework.jdbc.core.JdbcTemplate.class));
        ReflectionTestUtils.setField(service, "creditWallets", mock(CreditWalletService.class));
    }

    @Test
    void overviewPreservesOnlyTheReleasedClientCreditAccountContract() {
        var overview = service.getOverview(user.getEmail());
        assertEquals(user.getBillingCustomerId(), overview.status().billingCustomerId());
        assertEquals("FREE", overview.status().legacyPlan());
        assertTrue(overview.legacyCatalog().isEmpty());
    }

    @Test
    void duplicateWebhookShouldBeAcknowledgedWithoutSecondSync() {
        String body = """
                {"event":{"id":"event-1","type":"TRANSFER","environment":"PRODUCTION","app_user_id":"%s"}}
                """.formatted(user.getBillingCustomerId());
        when(webhookEvents.existsByProviderEventIdAndEnvironmentIn(eq("event-1"), any()))
                .thenReturn(false, true);
        when(users.findByBillingCustomerId(user.getBillingCustomerId()))
                .thenReturn(Optional.of(user));
        when(revenueCatClient.getCustomer(user.getBillingCustomerId()))
                .thenReturn(new RevenueCatCustomer(List.of(), CLOCK.instant()));

        service.processRevenueCatWebhook("Bearer secret", "signature", body);
        service.processRevenueCatWebhook("Bearer secret", "signature", body);

        verify(webhookVerifier, times(2))
                .verify("Bearer secret", "signature", body);
        verify(revenueCatClient, times(1))
                .getCustomer(user.getBillingCustomerId());
        verify(webhookEvents, times(1)).save(any());
    }

    @Test
    void transferWebhookShouldRefreshBothPreviousAndNewCustomer() {
        User destination = new User(
                "Destination User",
                "destination@example.com",
                "password"
        );
        ReflectionTestUtils.setField(destination, "id", 8L);
        String body = """
                {"event":{
                  "id":"transfer-1",
                  "type":"TRANSFER",
                  "app_user_id":"%s",
                  "transferred_from":["%s"],
                  "transferred_to":["%s"]
                }}
                """.formatted(
                destination.getBillingCustomerId(),
                user.getBillingCustomerId(),
                destination.getBillingCustomerId()
        );

        when(webhookEvents.existsByProviderEventIdAndEnvironmentIn(eq("transfer-1"), any()))
                .thenReturn(false);
        when(users.findByBillingCustomerId(user.getBillingCustomerId()))
                .thenReturn(Optional.of(user));
        when(users.findByBillingCustomerId(destination.getBillingCustomerId()))
                .thenReturn(Optional.of(destination));
        when(users.findByEmailForUpdate(destination.getEmail())).thenReturn(Optional.of(destination));
        when(users.findByIdForUpdate(8L)).thenReturn(Optional.of(destination));
        when(revenueCatClient.getCustomer(user.getBillingCustomerId()))
                .thenReturn(new RevenueCatCustomer(List.of(), CLOCK.instant()));
        when(revenueCatClient.getCustomer(destination.getBillingCustomerId()))
                .thenReturn(new RevenueCatCustomer(List.of(), CLOCK.instant()));

        service.processRevenueCatWebhook("Bearer secret", "signature", body);

        verify(revenueCatClient).getCustomer(user.getBillingCustomerId());
        verify(revenueCatClient).getCustomer(destination.getBillingCustomerId());
    }

    @Test
    void consumableWebhookGrantsOnlyExactCustomerAndDeduplicatesEvent() {
        var credits=mock(CreditWalletService.class);
        ReflectionTestUtils.setField(service,"creditWallets",credits);
        when(users.findByBillingCustomerId(user.getBillingCustomerId())).thenReturn(Optional.of(user));
        when(webhookEvents.existsByProviderEventIdAndEnvironmentIn(eq("credit-event"), any())).thenReturn(false,true);
        String body="""
            {"event":{"id":"credit-event","type":"NON_RENEWING_PURCHASE","environment":"PRODUCTION","app_user_id":"%s",
            "aliases":["foreign-customer"],"product_id":"eksper_analysis_5","transaction_id":"store-order","purchased_at_ms":1792400400000}}
            """.formatted(user.getBillingCustomerId());
        service.processRevenueCatWebhook("secret",null,body);
        service.processRevenueCatWebhook("secret",null,body);
        verify(credits,times(1)).purchase(eq(user),eq("eksper_analysis_5"),eq("store-order"),any(),eq(false),eq(false));
        verify(users,never()).findByBillingCustomerId("foreign-customer");
        verifyNoInteractions(revenueCatClient);
    }

    @Test
    void refundAfterAccountDeletionStillReachesTransactionLedger() {
        var credits=mock(CreditWalletService.class);
        ReflectionTestUtils.setField(service,"creditWallets",credits);
        service.processRevenueCatWebhook("secret",null,"""
            {"event":{"id":"refund-event","type":"CANCELLATION","environment":"PRODUCTION","app_user_id":"deleted-customer",
            "product_id":"eksper_analysis_5","transaction_id":"store-order"}}
            """);
        verify(credits).purchase(isNull(),eq("eksper_analysis_5"),eq("store-order"),isNull(),eq(true),eq(false));
    }

    @Test
    void refundReversalIsOrderedAndDelegatedWithoutWalkingAliasesOrCallingTheProvider() {
        var credits=mock(CreditWalletService.class);
        ReflectionTestUtils.setField(service,"creditWallets",credits);
        service.processRevenueCatWebhook("secret",null,"""
            {"event":{"id":"reverse-event","type":"REFUND_REVERSED","environment":"PRODUCTION",
            "app_user_id":"deleted-customer","aliases":["foreign-customer"],"product_id":"eksper_analysis_5",
            "transaction_id":"store-order","event_timestamp_ms":1792400400000}}
            """);
        verify(credits).purchaseEvent(isNull(),eq("eksper_analysis_5"),eq("store-order"),isNull(),
                eq("REFUND_REVERSED"),eq(false),eq(Instant.ofEpochMilli(1792400400000L)));
        verifyNoInteractions(revenueCatClient);
        verify(users,never()).findByBillingCustomerIdForUpdate("foreign-customer");
    }

    @Test
    void refundReversalWithoutProviderTimestampCannotChangeCredits() {
        var credits=mock(CreditWalletService.class);
        ReflectionTestUtils.setField(service,"creditWallets",credits);
        assertThrows(com.gorkem.vehicle_inspector.exception.InvalidBillingWebhookException.class,() ->
                service.processRevenueCatWebhook("secret",null,"""
                    {"event":{"id":"invalid-reversal","type":"REFUND_REVERSED","environment":"PRODUCTION",
                    "product_id":"eksper_analysis_5","transaction_id":"store-order"}}
                    """));
        verifyNoInteractions(credits);
        verify(webhookEvents,never()).save(any());
    }

    @Test
    void sandboxWebhookCannotGrantOrRefundProductionCredits() {
        var credits = mock(CreditWalletService.class);
        ReflectionTestUtils.setField(service, "creditWallets", credits);
        for (String type : List.of("NON_RENEWING_PURCHASE", "CANCELLATION")) {
            service.processRevenueCatWebhook("secret", null, """
                    {"event":{"id":"test-event","type":"%s","environment":"SANDBOX",
                    "app_user_id":"%s","product_id":"eksper_analysis_5","transaction_id":"test-order"}}
                    """.formatted(type, user.getBillingCustomerId()));
        }
        verify(credits).purchase(isNull(), eq("eksper_analysis_5"), eq("test-order"), isNull(), eq(true), eq(true));
        verifyNoInteractions(revenueCatClient);
        verify(webhookEvents).save(any());
    }

    @Test
    void syncSkipsSandboxConsumablesAndPreservesRealPurchaseProcessing() {
        var credits = mock(CreditWalletService.class);
        ReflectionTestUtils.setField(service, "creditWallets", credits);
        var testPurchase = new com.gorkem.vehicle_inspector.client.RevenueCatPurchase(
                "eksper_analysis_5", "test-order", CLOCK.instant(), true, "play_store", false);
        var realPurchase = new com.gorkem.vehicle_inspector.client.RevenueCatPurchase(
                "eksper_analysis_5", "real-order", CLOCK.instant(), false, "play_store", false);
        when(revenueCatClient.getCustomer(user.getBillingCustomerId())).thenReturn(
                new RevenueCatCustomer(List.of(testPurchase, realPurchase), null));
        service.sync(user.getEmail());
        verify(credits).lockPurchases(List.of("test-order","real-order"));
        verify(credits).reconcilePurchaseState(eq(user),eq("eksper_analysis_5"),eq("real-order"),any(),eq(false),isNull(),any(),eq(false));
        verifyNoMoreInteractions(credits);
    }

    @Test
    void allowlistedSandboxPurchaseAndMissedWebhookSyncUseSameEnvironmentAndStoreId() {
        var credits = mock(CreditWalletService.class);
        ReflectionTestUtils.setField(service, "creditWallets", credits);
        ReflectionTestUtils.setField(service, "sandboxPolicy",
                new com.gorkem.vehicle_inspector.service.billing.BillingSandboxPolicy(user.getBillingCustomerId()));
        when(users.findByBillingCustomerId(user.getBillingCustomerId())).thenReturn(Optional.of(user));
        service.processRevenueCatWebhook("secret", null, """
                {"event":{"id":"sandbox-event","type":"NON_RENEWING_PURCHASE","environment":"SANDBOX",
                "app_user_id":"%s","aliases":["foreign"],"product_id":"eksper_analysis_5",
                "transaction_id":"store-order","purchased_at_ms":1792400400000}}
                """.formatted(user.getBillingCustomerId()));
        when(revenueCatClient.getCustomer(user.getBillingCustomerId())).thenReturn(new RevenueCatCustomer(
                List.of(new com.gorkem.vehicle_inspector.client.RevenueCatPurchase(
                "eksper_analysis_5", "store-order", CLOCK.instant(), true, "play_store")), null));
        service.sync(user.getEmail());
        verify(credits, times(2)).purchase(eq(user), eq("eksper_analysis_5"), eq("store-order"), any(), eq(false), eq(true));
        verify(users, never()).findByBillingCustomerId("foreign");
        verify(webhookEvents).existsByProviderEventIdAndEnvironmentIn("sandbox-event", List.of("SANDBOX", "LEGACY"));
    }

    @Test
    void clientAttributesAndAuthorizedAliasCannotAuthorizeExactBuyer() {
        ReflectionTestUtils.setField(service, "sandboxPolicy",
                new com.gorkem.vehicle_inspector.service.billing.BillingSandboxPolicy(user.getBillingCustomerId()));
        var credits = mock(CreditWalletService.class);
        ReflectionTestUtils.setField(service, "creditWallets", credits);
        service.processRevenueCatWebhook("secret", null, """
                {"event":{"id":"foreign","type":"NON_RENEWING_PURCHASE","environment":"SANDBOX",
                "app_user_id":"foreign","aliases":["%s"],"subscriber_attributes":{"is_test_user":{"value":"true"}},
                "product_id":"eksper_analysis_5","transaction_id":"forged"}}
                """.formatted(user.getBillingCustomerId()));
        verifyNoInteractions(credits, revenueCatClient);
        verify(webhookEvents, never()).save(any());
    }

    @Test
    void missingOrUnknownWebhookEnvironmentCannotGrantCredits() {
        var credits = mock(CreditWalletService.class);
        ReflectionTestUtils.setField(service, "creditWallets", credits);
        for (String environment : List.of("null", "\"OTHER\"", "true")) {
            assertThrows(com.gorkem.vehicle_inspector.exception.InvalidBillingWebhookException.class,
                    () -> service.processRevenueCatWebhook("secret", null, """
                        {"event":{"id":"bad","type":"NON_RENEWING_PURCHASE","environment":%s,
                        "app_user_id":"%s","product_id":"eksper_analysis_5","transaction_id":"forged"}}
                        """.formatted(environment, user.getBillingCustomerId())));
        }
        verifyNoInteractions(credits, revenueCatClient);
    }

    @Test
    void invalidWebhookAuthorizationStopsBeforeAnyLookupOrGrant() {
        doThrow(new com.gorkem.vehicle_inspector.exception.InvalidBillingWebhookException("unauthorized"))
                .when(webhookVerifier).verify(any(), any(), any());
        assertThrows(com.gorkem.vehicle_inspector.exception.InvalidBillingWebhookException.class,
                () -> service.processRevenueCatWebhook("bad", "bad", "{}"));
        verifyNoInteractions(users, webhookEvents, revenueCatClient);
    }
}
