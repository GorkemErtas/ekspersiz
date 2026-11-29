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
    @Test void officialV1AppleNumericAndStringIdsAndGoogleRenewalIdsPreserveTheDatedSnapshot() {
        for(String[] item:new String[][]{{"app_store","1000000652379790"},{"app_store","\"1000000652379790\""},{"play_store","\"GPA.6801-7988-0152-76034..5\""}}) {
            var http=mock(RestTemplate.class);
            var body=new ObjectMapper().readTree("""
                {"request_date_ms":1792404020000,"subscriber":{"subscriptions":{"eksper_business_monthly:monthly":{
                 "purchase_date":"2026-10-19T10:00:00Z","expires_date":"2026-11-19T10:00:00Z",
                 "is_sandbox":false,"store":"%s","store_transaction_id":%s}}}}
                """.formatted(item[0],item[1]));
            when(http.exchange(anyString(),eq(HttpMethod.GET),any(HttpEntity.class),eq(JsonNode.class),eq("customer"))).thenReturn(ResponseEntity.ok(body));
            var customer=new RevenueCatClient(http,"https://api.revenuecat.com/v1","test-key").getCustomer("customer");
            assertEquals(item[1].replace("\"",""),customer.subscriptions().getFirst().storeTransactionId());
            assertEquals(java.time.Instant.ofEpochMilli(1792404020000L),customer.observedAt());
        }
    }

    @Test void subscriptionPreservesEnvironmentCanonicalIdentityBasePlanAndGracePeriod() {
        var http=mock(RestTemplate.class);
        var body=new ObjectMapper().readTree("""
            {"subscriber":{"original_app_user_id":"canonical-customer","subscriptions":{"eksper_business_monthly:monthly":{
            "purchase_date":"2026-10-27T09:00:00Z","expires_date":"2026-10-27T09:05:00Z",
            "grace_period_expires_date":"2026-10-27T09:07:00Z","is_sandbox":true,"store":"play_store",
            "unsubscribe_detected_at":"2026-10-27T09:01:00Z","store_transaction_id":"GPA.verified..3",
            "original_transaction_id":"GPA.verified"}}}}
            """);
        when(http.exchange(anyString(),eq(HttpMethod.GET),any(HttpEntity.class),eq(JsonNode.class),eq("canonical-customer")))
                .thenReturn(ResponseEntity.ok(body));
        var result=new RevenueCatClient(http,"https://api.revenuecat.com/v1","secret").getCustomer("canonical-customer");
        assertEquals("canonical-customer",result.originalAppUserId());
        var receipt=result.subscriptions().getFirst();
        assertEquals("eksper_business_monthly:monthly",receipt.productId());
        assertTrue(receipt.sandbox());
        assertFalse(receipt.autoRenewing());
        assertEquals(java.time.Instant.parse("2026-10-27T09:07:00Z"),receipt.accessEndsAt());
        assertEquals("GPA.verified..3",receipt.storeTransactionId());
        assertEquals("GPA.verified",receipt.originalTransactionId());
    }

    @Test void subscriptionWithUnknownEnvironmentIsRejected() {
        var http=mock(RestTemplate.class);
        var body=new ObjectMapper().readTree("""
                {"subscriber":{"subscriptions":{"eksper_business_monthly":{"is_sandbox":"false"}}}}
                """);
        when(http.exchange(anyString(),eq(HttpMethod.GET),any(HttpEntity.class),eq(JsonNode.class),eq("customer")))
                .thenReturn(ResponseEntity.ok(body));
        assertThrows(com.gorkem.vehicle_inspector.exception.BillingProviderException.class,
                () -> new RevenueCatClient(http,"https://api.revenuecat.com/v1","secret").getCustomer("customer"));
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
