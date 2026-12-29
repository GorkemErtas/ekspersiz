package com.gorkem.vehicle_inspector.client;

import com.gorkem.vehicle_inspector.exception.BillingProviderException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;

/** Read-only v2 supplement: v1 consumable responses do not guarantee a refund status. */
@Component
public class RevenueCatPurchaseStateClient {
    public enum State { OWNED, REFUNDED }
    private final RestTemplate http;
    private final String baseUrl, projectId, key;
    public RevenueCatPurchaseStateClient(@org.springframework.beans.factory.annotation.Qualifier("revenueCatRestTemplate") RestTemplate http,
            @Value("${application.billing.revenuecat.v2-base-url:https://api.revenuecat.com/v2}") String baseUrl,
            @Value("${application.billing.revenuecat.project-id:}") String projectId,
            @Value("${application.billing.revenuecat.v2-secret-api-key:}") String key) {
        this.http=http; this.baseUrl=baseUrl.replaceAll("/+$","");
        this.projectId=projectId==null?"":projectId.trim(); this.key=key==null?"":key.trim();
    }
    public State currentState(RevenueCatPurchase purchase) {
        if (key.isBlank() || !projectId.matches("[A-Za-z0-9_-]+")
                || purchase.store() == null || purchase.store().isBlank()
                || purchase.purchasedAt() == null || purchase.transactionId() == null
                || purchase.transactionId().isBlank())
            throw unavailable();
        var uri=UriComponentsBuilder.fromUriString(baseUrl).path("/projects/{project}/purchases")
                .queryParam("store_purchase_identifier","{transaction}")
                .encode().buildAndExpand(projectId,purchase.transactionId()).toUri();
        var headers=new HttpHeaders(); headers.setBearerAuth(key);
        try {
            var response=http.exchange(uri,HttpMethod.GET,new HttpEntity<>(headers),JsonNode.class).getBody();
            if (response==null || !response.path("items").isArray() || response.hasNonNull("next_page")) throw unavailable();
            JsonNode match=null;
            for(var item:response.path("items")) {
                if ("purchase".equals(item.path("object").asText())
                        && purchase.transactionId().equals(item.path("store_purchase_identifier").asText())
                        && java.util.Objects.equals(purchase.store(),item.path("store").asText())
                        && (purchase.sandbox()?"sandbox":"production").equals(item.path("environment").asText())) {
                    if (match!=null) throw unavailable();
                    match=item;
                }
            }
            if (match==null) throw unavailable();
            return switch(match.path("status").asText()) {
                case "owned" -> State.OWNED;
                case "refunded" -> State.REFUNDED;
                default -> throw unavailable();
            };
        } catch(RestClientException error) {
            // Never propagate headers or provider response bodies containing customer data.
            throw unavailable();
        }
    }
    private BillingProviderException unavailable() {
        return new BillingProviderException("Satın alma iadesinin güncel durumu doğrulanamadı. Kredi ve borç kayıtlarınız korunuyor; lütfen yeniden deneyin.",null);
    }
}
