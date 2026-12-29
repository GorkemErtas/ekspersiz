package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.client.*;
import com.gorkem.vehicle_inspector.exception.BillingProviderException;
import org.junit.jupiter.api.Test;
import org.springframework.http.*;
import org.springframework.web.client.RestTemplate;
import tools.jackson.databind.*;

import java.net.URI;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RevenueCatPurchaseStateClientTest {
    private final RestTemplate http=mock(RestTemplate.class);
    private final RevenueCatPurchaseStateClient client=new RevenueCatPurchaseStateClient(http,"https://api.revenuecat.com/v2","proj_test","v2-test-key");
    private RevenueCatPurchase purchase() { return new RevenueCatPurchase("eksper_analysis_5","1000000652379790",Instant.EPOCH,false,"app_store"); }
    private void response(String json) {
        when(http.exchange(any(URI.class),eq(HttpMethod.GET),any(HttpEntity.class),eq(JsonNode.class)))
                .thenReturn(ResponseEntity.ok(new ObjectMapper().readTree(json)));
    }
    private String item(String status,String store,String environment,String id) {
        return "{\"object\":\"purchase\",\"status\":\""+status+"\",\"store\":\""+store+"\",\"environment\":\""+environment+"\",\"store_purchase_identifier\":\""+id+"\"}";
    }
    @Test void exactProductionStoreTransactionCanBeOwnedOrRefundedAndOnlyReadRequestsAreSent() {
        for(String status:new String[]{"owned","refunded"}) {
            response("{\"items\":["+item(status,"app_store","production",purchase().transactionId())+"],\"next_page\":null}");
            assertEquals(status.equals("owned")?RevenueCatPurchaseStateClient.State.OWNED:RevenueCatPurchaseStateClient.State.REFUNDED,client.currentState(purchase()));
        }
        verify(http,times(2)).exchange(argThat((URI uri) -> uri.getPath().equals("/v2/projects/proj_test/purchases")
                        && uri.getQuery().equals("store_purchase_identifier=1000000652379790")),eq(HttpMethod.GET),
                argThat((HttpEntity<?> request) -> "Bearer v2-test-key".equals(request.getHeaders().getFirst("Authorization"))),eq(JsonNode.class));
        verifyNoMoreInteractions(http);
    }
    @Test void missingV2ConfigurationNeverFallsBackToTheV1SecretOrNetwork() {
        assertThrows(BillingProviderException.class,() -> new RevenueCatPurchaseStateClient(http,"https://api.revenuecat.com/v2","","").currentState(purchase()));
        verifyNoInteractions(http);
    }
    @Test void incompleteStoreEvidenceCannotAuthorizeAStateChangeOrTriggerANetworkRequest() {
        var sku = "eksper_analysis_5";
        var id = "test-order";
        for (var incomplete : java.util.List.of(
                new RevenueCatPurchase(sku, id, Instant.EPOCH, true, null),
                new RevenueCatPurchase(sku, id, Instant.EPOCH, true, " "),
                new RevenueCatPurchase(sku, id, null, false, "play_store"),
                new RevenueCatPurchase(sku, "", Instant.EPOCH, false, "play_store"))) {
            assertThrows(BillingProviderException.class, () -> client.currentState(incomplete));
        }
        verifyNoInteractions(http);
    }
    @Test void wrongEnvironmentStoreTransactionUnknownStatusAndAmbiguousOrIncompleteListsCannotRestoreCredits() {
        String good=item("owned","app_store","production",purchase().transactionId());
        for(String body:new String[]{"{\"items\":[]}","{\"items\":["+item("owned","app_store","sandbox",purchase().transactionId())+"]}",
                "{\"items\":["+item("owned","play_store","production",purchase().transactionId())+"]}",
                "{\"items\":["+item("owned","app_store","production","other")+"]}",
                "{\"items\":["+item("pending","app_store","production",purchase().transactionId())+"]}",
                "{\"items\":["+good+","+good+"]}","{\"items\":["+good+"],\"next_page\":\"/more\"}"}) {
            response(body); assertThrows(BillingProviderException.class,() -> client.currentState(purchase()));
        }
    }
    @Test void providerFailuresAreClosedAndDoNotExposeResponseBodies() {
        when(http.exchange(any(URI.class),eq(HttpMethod.GET),any(HttpEntity.class),eq(JsonNode.class)))
                .thenThrow(new org.springframework.web.client.RestClientException("sensitive-provider-body"));
        var error=assertThrows(BillingProviderException.class,() -> client.currentState(purchase()));
        assertFalse(error.getMessage().contains("sensitive-provider-body")); assertNull(error.getCause());
    }
    @Test void queryIdentifiersAreEncodedAsOneValue() {
        String id="order+one/&state=owned";
        var purchase=new RevenueCatPurchase("eksper_analysis_5",id,Instant.EPOCH,false,"play_store");
        response("{\"items\":["+item("owned","play_store","production",id)+"]}");
        assertEquals(RevenueCatPurchaseStateClient.State.OWNED,client.currentState(purchase));
        verify(http).exchange(argThat((URI uri) -> uri.getRawQuery().contains("%2B") && uri.getRawQuery().contains("%26state%3Downed")),
                eq(HttpMethod.GET),any(HttpEntity.class),eq(JsonNode.class));
    }
}
