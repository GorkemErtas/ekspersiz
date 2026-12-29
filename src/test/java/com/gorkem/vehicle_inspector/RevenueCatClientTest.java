package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.client.RevenueCatClient;
import org.junit.jupiter.api.Test;
import org.springframework.http.*;
import org.springframework.web.client.RestTemplate;
import tools.jackson.databind.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RevenueCatClientTest {
    @Test void omittedConsumableRefundStateIsUnknownAndExplicitNullIsKnownUnrefunded() {
        var http=mock(RestTemplate.class);
        var body=new ObjectMapper().readTree("""
            {"request_date":"2026-10-19T10:00:00Z","subscriber":{"non_subscriptions":{"eksper_analysis_5":[
             {"store_transaction_id":"unknown","is_sandbox":false,"store":"app_store"},
             {"store_transaction_id":"explicit","is_sandbox":false,"store":"app_store","refunded_at":null}]}}}
            """);
        when(http.exchange(anyString(),eq(HttpMethod.GET),any(HttpEntity.class),eq(JsonNode.class),eq("customer"))).thenReturn(ResponseEntity.ok(body));
        var customer=new RevenueCatClient(http,"https://api.revenuecat.com/v1","test-key").getCustomer("customer");
        assertFalse(customer.purchases().getFirst().refundStateKnown());
        assertTrue(customer.purchases().get(1).refundStateKnown()); assertFalse(customer.purchases().get(1).refunded());
        assertEquals(java.time.Instant.parse("2026-10-19T10:00:00Z"),customer.observedAt());
    }
    @Test void providerSubscriptionDataCannotGrantCreditsOrBlockConsumables() {
        var http = mock(RestTemplate.class);
        var body = new ObjectMapper().readTree("""
            {"request_date_ms":1792404020000,"subscriber":{
              "subscriptions":{"eksper_pro_monthly":{"is_sandbox":"false"}},
              "non_subscriptions":{"eksper_analysis_5":[
                {"store_transaction_id":"GPA.123","is_sandbox":false,"store":"play_store"}]}}}
            """);
        when(http.exchange(anyString(), eq(HttpMethod.GET), any(HttpEntity.class), eq(JsonNode.class), eq("customer")))
                .thenReturn(ResponseEntity.ok(body));
        var customer = new RevenueCatClient(http, "https://api.revenuecat.com/v1", "key").getCustomer("customer");
        assertEquals(1, customer.purchases().size());
        assertEquals("GPA.123", customer.purchases().getFirst().transactionId());
        assertEquals(java.time.Instant.ofEpochMilli(1792404020000L), customer.observedAt());
    }

    @Test void unknownEnvironmentNeverDefaultsToProduction() {
        for (String flag : new String[]{"null", "\"false\"", "1"}) {
            var http = mock(RestTemplate.class);
            var body = new ObjectMapper().readTree("""
                {"subscriber":{"non_subscriptions":{"eksper_analysis_5":[
                {"store_transaction_id":"order","is_sandbox":%s}]}}}
                """.formatted(flag));
            when(http.exchange(anyString(), eq(HttpMethod.GET), any(HttpEntity.class), eq(JsonNode.class), eq("customer")))
                    .thenReturn(ResponseEntity.ok(body));
            assertThrows(com.gorkem.vehicle_inspector.exception.BillingProviderException.class,
                    () -> new RevenueCatClient(http,"https://api.revenuecat.com/v1","key").getCustomer("customer"));
        }
    }
    @Test void reconciliationUsesStoreIdAndPreservesRefunds() {
        var http=mock(RestTemplate.class);
        var body=new ObjectMapper().readTree("""
            {"subscriber":{"non_subscriptions":{"eksper_analysis_5":[
              {"id":"rc-internal-id","is_sandbox":true,"store_transaction_id":"GPA.store-order","purchase_date":"2026-10-19T09:00:00Z","refunded_at":"2026-10-19T10:00:00Z"},
              {"id":"no-store-id","purchase_date":"2026-10-19T09:00:00Z"}
            ]}}}
            """);
        when(http.exchange(anyString(),eq(HttpMethod.GET),any(HttpEntity.class),eq(JsonNode.class),eq("customer")))
                .thenReturn(ResponseEntity.ok(body));
        var result=new RevenueCatClient(http,"https://api.revenuecat.com/v1","test-key").getCustomer("customer");
        assertEquals(1,result.purchases().size());
        assertEquals("GPA.store-order",result.purchases().getFirst().transactionId());
        assertTrue(result.purchases().getFirst().refunded());
        assertEquals(java.time.Instant.parse("2026-10-19T10:00:00Z"),result.purchases().getFirst().refundedAt());
        assertTrue(result.purchases().getFirst().sandbox());
    }
}
