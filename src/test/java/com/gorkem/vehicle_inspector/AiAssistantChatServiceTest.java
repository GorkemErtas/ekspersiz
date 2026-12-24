package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.client.AiAssistantClient;
import com.gorkem.vehicle_inspector.dto.request.AiAssistantChatRequest;
import com.gorkem.vehicle_inspector.dto.response.*;
import com.gorkem.vehicle_inspector.service.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiAssistantChatServiceTest {
    @Test
    void creditModeReservesBeforePlannerReleasesFailuresAndReplaysCompletedResponse() throws Exception {
        var client=mock(AiAssistantClient.class);
        var entitlement=mock(AiAssistantEntitlementService.class);
        var generation=mock(AiAssistantGenerationService.class);
        var credits=mock(CreditWalletService.class);
        var context=mock(UserLookup.class);
        var user=new com.gorkem.vehicle_inspector.entity.User("Test","user@example.com","unused");
        var service = new AiAssistantChatService(client, entitlement, mock(AiAssistantToolContextService.class),
                generation, credits, context);
        when(context.requireUser(user.getEmail())).thenReturn(user);
        var request=new AiAssistantChatRequest("Lastik basıncı?",null,List.of(),UUID.randomUUID());
        when(credits.reserve(eq(user),eq("ASSISTANT"),anyString(),anyString()))
                .thenThrow(new com.gorkem.vehicle_inspector.exception.InsufficientAnalysisCreditException("No credits"));
        assertThrows(com.gorkem.vehicle_inspector.exception.InsufficientAnalysisCreditException.class,() -> service.chat(request,user.getEmail()));
        verifyNoInteractions(client,generation);
        var token=UUID.randomUUID();
        doReturn(new CreditWalletService.Reservation(token,false)).when(credits)
                .reserve(eq(user),eq("ASSISTANT"),anyString(),anyString());
        when(entitlement.status(user.getEmail())).thenReturn(status(1));
        when(client.plan(anyString(),anyList(),isNull())).thenThrow(new IllegalStateException("provider unavailable"));
        assertThrows(IllegalStateException.class,() -> service.chat(request,user.getEmail()));
        verify(credits).release(user,token);
        verify(credits,never()).completeWithResponse(any(),any(),anyString());
        doReturn(plan(true,false,null,List.of())).when(client).plan(anyString(),anyList(),isNull());
        when(generation.generate(anyString(),any(),isNull(),anyList(),isNull())).thenReturn("Yanıt");
        var result=service.chat(request,user.getEmail());
        assertTrue(result.quotaConsumed());
        var json=org.mockito.ArgumentCaptor.forClass(String.class);
        verify(credits).completeWithResponse(eq(user),eq(token),json.capture());
        when(credits.reserve(eq(user),eq("ASSISTANT"),anyString(),anyString()))
                .thenReturn(new CreditWalletService.Reservation(token,true));
        when(credits.response(user,token)).thenReturn(json.getValue());
        clearInvocations(client,generation);
        assertEquals(result,service.chat(request,user.getEmail()));
        verifyNoInteractions(client,generation);
    }

    private final CreditWalletService wallet = mock(CreditWalletService.class);
    private final UUID held = UUID.randomUUID();

    private AiAssistantChatService chat(AiAssistantClient client, AiAssistantEntitlementService entitlement,
            AiAssistantToolContextService tools, AiAssistantGenerationService generation) {
        var lookup = mock(UserLookup.class);
        var user = new com.gorkem.vehicle_inspector.entity.User("Test", "user@example.com", "unused");
        when(lookup.requireUser(anyString())).thenReturn(user);
        when(wallet.reserve(eq(user), eq("ASSISTANT"), anyString(), anyString()))
                .thenReturn(new CreditWalletService.Reservation(held, false));
        when(entitlement.status(anyString())).thenReturn(status(2));
        return new AiAssistantChatService(client, entitlement, tools, generation, wallet, lookup);
    }

    @Test
    void lockedAccountStopsBeforeAnyAiCallAndReleasesHold() {
        var client = mock(AiAssistantClient.class);
        var entitlement = mock(AiAssistantEntitlementService.class);
        var tools = mock(AiAssistantToolContextService.class);
        var generation = mock(AiAssistantGenerationService.class);
        var service = chat(client, entitlement, tools, generation);
        when(entitlement.status("free@example.com")).thenReturn(new AiAssistantEntitlementResponse(
                com.gorkem.vehicle_inspector.entity.AiAssistantAccessStatus.LOCKED,
                false, 0, 0, 0, 0, null, null, null, "CREDITS"));
        assertThrows(IllegalStateException.class, () -> service.chat(new AiAssistantChatRequest(
                "Aracımda çizik var mı?", null, List.of()), "free@example.com"));
        verifyNoInteractions(client, tools, generation);
        verify(wallet).release(any(), eq(held));
    }

    @Test
    void anAllowedToolWithTheWrongIntentCannotAccessUserData() {
        var client = mock(AiAssistantClient.class);
        var tools = mock(AiAssistantToolContextService.class);
        var generation = mock(AiAssistantGenerationService.class);
        var service = chat(client, mock(AiAssistantEntitlementService.class), tools, generation);
        when(client.plan(anyString(), anyList(), isNull())).thenReturn(plan(true, false, "getMyVehicles", List.of()));
        assertThrows(IllegalStateException.class, () -> service.chat(
                new AiAssistantChatRequest("Hasar geçmişim?", null, List.of()), "user@example.com"));
        verifyNoInteractions(tools, generation);
        verify(wallet).release(any(), eq(held));
    }

    @Test
    void privateToolRequiresSelectedVehicleAndNeverFallsBackToSearch() {
        var client = mock(AiAssistantClient.class);
        var tools = mock(AiAssistantToolContextService.class);
        var generation = mock(AiAssistantGenerationService.class);
        var service = chat(client, mock(AiAssistantEntitlementService.class), tools, generation);
        when(client.plan(anyString(), anyList(), isNull())).thenReturn(plan(true, false, "getDamageHistory", List.of()));
        assertFalse(service.chat(new AiAssistantChatRequest("Hasar geçmişim?", null, List.of()),
                "user@example.com").quotaConsumed());
        verifyNoInteractions(tools, generation);
        verify(wallet).release(any(), eq(held));
    }

    @Test
    void outOfScopeDoesNotConsumeQuota() {
        var client = mock(AiAssistantClient.class);
        var entitlement = mock(AiAssistantEntitlementService.class);
        var tools = mock(AiAssistantToolContextService.class);
        var generation = mock(AiAssistantGenerationService.class);
        var service = chat(client, entitlement, tools, generation);

        when(client.plan(eq("Bana şiir yaz"), anyList(), isNull())).thenReturn(plan(false, false, null, List.of()));
        when(entitlement.status("user@example.com")).thenReturn(status(3));

        var response = service.chat(
                new AiAssistantChatRequest("Bana şiir yaz", null, List.of()),
                "user@example.com");

        assertFalse(response.quotaConsumed());
        assertEquals(3, response.remainingToday());
        verify(entitlement).recordOutOfScope("user@example.com");
        verify(wallet).release(any(), eq(held));
        verify(wallet, never()).completeWithResponse(any(), any(), any());
        verifyNoInteractions(generation);
    }

    @Test
    void weakRagEvidenceIsRefusedWithoutQuota() {
        var client = mock(AiAssistantClient.class);
        var entitlement = mock(AiAssistantEntitlementService.class);
        var tools = mock(AiAssistantToolContextService.class);
        var generation = mock(AiAssistantGenerationService.class);
        var service = chat(client, entitlement, tools, generation);

        when(client.plan(eq("Lastik basıncı?"), anyList(), isNull())).thenReturn(plan(true, true, null, List.of()));
        when(entitlement.status("user@example.com")).thenReturn(status(3));

        var response = service.chat(
                new AiAssistantChatRequest("Lastik basıncı?", null, List.of()),
                "user@example.com");

        assertFalse(response.quotaConsumed());
        verify(wallet).release(any(), eq(held));
        verify(wallet, never()).completeWithResponse(any(), any(), any());
        verifyNoInteractions(generation);
    }


    @Test
    void clarificationDoesNotConsumeQuota() {
        var client = mock(AiAssistantClient.class);
        var entitlement = mock(AiAssistantEntitlementService.class);
        var tools = mock(AiAssistantToolContextService.class);
        var generation = mock(AiAssistantGenerationService.class);
        var service = chat(client, entitlement, tools, generation);

        var plan = new AiAssistantPlanResponse(
                "VEHICLE_SPEC", true, false, "PUBLIC_WEB", null, "missing vehicle year",
                0.95, 0.90, 0.0, true, true,
                "Bunu doğru yanıtlayabilmem için model yılı bilgisini paylaşır mısınız?",
                List.of(), null);
        when(client.plan(eq("Corolla kaç airbag?"), anyList(), isNull())).thenReturn(plan);
        when(entitlement.status("user@example.com")).thenReturn(status(3));

        var response = service.chat(
                new AiAssistantChatRequest("Corolla kaç airbag?", null, List.of()),
                "user@example.com");

        assertFalse(response.quotaConsumed());
        assertTrue(response.answer().contains("model yılı"));
        verify(wallet).release(any(), eq(held));
        verify(wallet, never()).completeWithResponse(any(), any(), any());
        verify(entitlement, never()).recordOutOfScope(anyString());
        verifyNoInteractions(generation);
    }

    @Test
    void successfulAnswerConsumesReservationAndCarriesSourcesAndHistory() {
        var client = mock(AiAssistantClient.class);
        var entitlement = mock(AiAssistantEntitlementService.class);
        var tools = mock(AiAssistantToolContextService.class);
        var generation = mock(AiAssistantGenerationService.class);
        var service = chat(client, entitlement, tools, generation);
        var context = List.of(new AiAssistantPlanResponse.AiAssistantRetrievedContext(
                "Kredi Paketleri", "APP_HELP", "İçerik", 0.91,
                "EksperSiz Bilgi Bankası", null));
        var history = List.of(new AiAssistantChatRequest.HistoryMessage(
                "user", "Analiz kredisi ne kadar süre geçerli?"));

        when(client.plan(eq("Nereden kontrol edeyim?"), anyList(), isNull()))
                .thenReturn(plan(true, true, null, context));
        when(generation.generate(eq("Nereden kontrol edeyim?"), any(), isNull(), eq(history), isNull()))
                .thenReturn("Krediler ve Paketler ekranından kontrol edin.");
        when(entitlement.status("user@example.com")).thenReturn(status(2));

        var response = service.chat(
                new AiAssistantChatRequest("Nereden kontrol edeyim?", null, history),
                "user@example.com");

        assertTrue(response.quotaConsumed());
        assertEquals(2, response.remainingToday());
        assertEquals(1, response.sources().size());
        assertEquals("EksperSiz Bilgi Bankası", response.sources().getFirst().name());
        verify(wallet).completeWithResponse(any(), eq(held), anyString());
    }


    @Test
    void selectedVehicleAndHistoryArePassedToPlanner() {
        var client = mock(AiAssistantClient.class);
        var entitlement = mock(AiAssistantEntitlementService.class);
        var tools = mock(AiAssistantToolContextService.class);
        var generation = mock(AiAssistantGenerationService.class);
        var service = chat(client, entitlement, tools, generation);
        var history = List.of(new AiAssistantChatRequest.HistoryMessage(
                "user", "Mercedes aracım için"));

        when(tools.getVehicle(42L, "user@example.com")).thenReturn(
                new AiAssistantVehicleToolResponse(42L, "34ABC123",
                        "Mercedes-Benz", "E Serisi", 2021, 50000, true));
        when(client.plan(eq("Lastik basınçları ne olmalı"), anyList(), anyMap()))
                .thenReturn(plan(true, false, null, List.of()));
        when(generation.generate(anyString(), any(), isNull(), eq(history), anyMap()))
                .thenReturn("Yanıt");
        when(entitlement.status("user@example.com")).thenReturn(status(2));

        service.chat(new AiAssistantChatRequest(
                "Lastik basınçları ne olmalı", 42L, history), "user@example.com");

        verify(client).plan(
                eq("Lastik basınçları ne olmalı"),
                eq(List.of(Map.of("role", "user", "content", "Mercedes aracım için"))),
                eq(Map.of("brand", "Mercedes-Benz", "model", "E Serisi", "modelYear", 2021)));
    }


    @Test
    void generationFailureReleasesReservation() {
        var client = mock(AiAssistantClient.class);
        var entitlement = mock(AiAssistantEntitlementService.class);
        var tools = mock(AiAssistantToolContextService.class);
        var generation = mock(AiAssistantGenerationService.class);
        var service = chat(client, entitlement, tools, generation);

        when(client.plan(eq("Motor yağı ne zaman değişir?"), anyList(), isNull()))
                .thenReturn(plan(true, false, null, List.of()));
        when(generation.generate(anyString(), any(), isNull(), any(), any()))
                .thenThrow(new RuntimeException("provider unavailable"));

        assertThrows(RuntimeException.class, () -> service.chat(
                new AiAssistantChatRequest("Motor yağı ne zaman değişir?", null, List.of()),
                "user@example.com"));

        verify(wallet).release(any(), eq(held));
        verify(wallet, never()).completeWithResponse(any(), any(), any());
    }

    private AiAssistantPlanResponse plan(boolean inScope, boolean useRag, String tool,
            List<AiAssistantPlanResponse.AiAssistantRetrievedContext> context) {
        return new AiAssistantPlanResponse(
                useRag ? "APP_HELP" : tool == null ? "VEHICLE_GENERAL" : "DAMAGE_HISTORY", inScope, useRag, !inScope ? "NONE" :
    useRag ? "APP_KNOWLEDGE" :
    (tool == null ? "PUBLIC_WEB" : "USER_DATA"), tool, "test", 0.9, 0.9,
                context.isEmpty() && useRag ? 0.2 : 0.9,
                !useRag || !context.isEmpty(), false, null, context, null);
    }

    private AiAssistantEntitlementResponse status(int remaining) {
        return new AiAssistantEntitlementResponse(
                com.gorkem.vehicle_inspector.entity.AiAssistantAccessStatus.TRIAL,
                remaining > 0, 3, 3 - remaining, remaining, 0,
                null, null, null, "DAILY");
    }
}
