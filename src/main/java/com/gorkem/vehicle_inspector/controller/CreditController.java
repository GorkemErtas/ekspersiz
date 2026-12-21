package com.gorkem.vehicle_inspector.controller;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.gorkem.vehicle_inspector.service.CreditWalletService;
import com.gorkem.vehicle_inspector.service.UserLookup;
import com.gorkem.vehicle_inspector.service.billing.CreditCatalog;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/credits")
public class CreditController {
    private final CreditWalletService credits;
    private final UserLookup userLookup;

    public CreditController(CreditWalletService credits, UserLookup userLookup) {
        this.credits = credits;
        this.userLookup = userLookup;
    }

    public record Overview(CreditWalletService.Account personal, List<?> products) {}

    // Earlier RN builds require product.business === false for both display and checkout.
    private record LegacyProduct(@JsonUnwrapped CreditCatalog.Product product) {
        public boolean isBusiness() { return false; }
    }

    @GetMapping
    public Overview overview(Authentication auth,
                             @RequestHeader(value = "X-Workspace", required = false) String legacyHeader) {
        var account = credits.account(userLookup.requireUser(auth.getName()));
        var products = CreditCatalog.products();
        return new Overview(account, "PERSONAL".equals(legacyHeader)
                ? products.stream().map(LegacyProduct::new).toList() : products);
    }

    @PostMapping("/purchase-intents/{productId}")
    public Map<String,String> prepare(@PathVariable String productId, Authentication auth) {
        var user = userLookup.requireUser(auth.getName());
        return Map.of("id", credits.preparePurchase(user, productId).toString());
    }

    @GetMapping("/purchases/{transaction}")
    public Map<String,Boolean> purchase(@PathVariable String transaction, Authentication auth) {
        var user = userLookup.requireUser(auth.getName());
        return Map.of("confirmed", credits.purchaseConfirmed(user, transaction));
    }
}
