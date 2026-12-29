package com.gorkem.vehicle_inspector.service;

import com.gorkem.vehicle_inspector.dto.response.AnalysisQuotaResponse;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AnalysisQuotaService {
    private final UserLookup userLookup;
    private final CreditWalletService wallets;

    public AnalysisQuotaService(UserLookup userLookup, CreditWalletService wallets) {
        this.userLookup = userLookup;
        this.wallets = wallets;
    }

    @Transactional
    public AnalysisQuotaResponse getQuota(String email) {
        var account = wallets.account(userLookup.requireUser(email));
        return new AnalysisQuotaResponse(account.balances().get("ANALYSIS").available());
    }
}
