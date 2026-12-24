package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.config.LegacyClientConfig;
import com.gorkem.vehicle_inspector.controller.CreditController;
import com.gorkem.vehicle_inspector.entity.User;
import com.gorkem.vehicle_inspector.service.CreditWalletService;
import com.gorkem.vehicle_inspector.service.UserLookup;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.handler.MappedInterceptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LegacyClientConfigTest extends InterceptorRegistry {
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    LegacyClientConfigTest() {
        new LegacyClientConfig().addInterceptors(this);
    }

    private boolean allowed(String path, String... headers) throws Exception {
        var request = new MockHttpServletRequest("POST", "/api/v1/" + path);
        for (var header : headers) request.addHeader("X-Workspace", header);
        var interceptor = (MappedInterceptor) getInterceptors().getFirst();
        return interceptor.getInterceptor().preHandle(request, response, this);
    }

    @Test void missingOrExplicitPersonalHeadersWork() throws Exception {
        assertTrue(allowed("vehicles"));
        assertNull(response.getHeader("X-Workspace"));
        assertTrue(allowed("vehicles", "PERSONAL"));
        assertEquals("PERSONAL", response.getHeader("X-Workspace"));
    }

    @Test void conflictingOrObsoleteHeadersCannotSelectAnIndividualAccount() throws Exception {
        assertFalse(allowed("credits", "BUSINESS"));
        assertEquals(403, response.getStatus());
        assertTrue(response.getContentAsString().contains("WORKSPACE_UNAVAILABLE"));
        assertFalse(allowed("vehicles", "PERSONAL", "BUSINESS"));
        assertFalse(allowed("vehicles", "UNKNOWN"));
        assertNull(response.getHeader("X-Workspace"));
    }

    @Test void legacyCheckoutGetsTheRequiredFalseFlagOnlyOnExplicitPersonalRequests() throws Exception {
        var users = mock(UserLookup.class);
        var wallet = mock(CreditWalletService.class);
        var user = mock(User.class);
        var auth = new TestingAuthenticationToken("user@example.com", "unused");
        when(users.requireUser(auth.getName())).thenReturn(user);
        when(wallet.account(user)).thenReturn(new CreditWalletService.Account("user:1", true, java.util.Map.of(), 0, 1));
        var interceptor = (MappedInterceptor) getInterceptors().getFirst();
        var mvc = MockMvcBuilders.standaloneSetup(new CreditController(wallet, users))
                .addInterceptors(interceptor.getInterceptor()).build();

        mvc.perform(get("/api/v1/credits").principal(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.products[0].business").doesNotExist());
        mvc.perform(get("/api/v1/credits").principal(auth).header("X-Workspace", "PERSONAL"))
                .andExpect(status().isOk()).andExpect(header().string("X-Workspace", "PERSONAL"))
                .andExpect(jsonPath("$.personal.canPurchase").value(true))
                .andExpect(jsonPath("$.products[0].productId").value("eksper_analysis_1"))
                .andExpect(jsonPath("$.products[0].business").value(false));
        mvc.perform(get("/api/v1/credits").principal(auth).header("X-Workspace", "BUSINESS"))
                .andExpect(status().isForbidden());
        verify(wallet, times(2)).account(user);
    }

    @Test void removedEndpointsAreExplicitlyRetired() throws Exception {
        for (String path : new String[]{"workspace","business-accounts/1","business-invitations","business-members/1"}) {
            assertFalse(allowed(path, "PERSONAL"));
            assertEquals(410, response.getStatus());
        }
    }
}
