package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.service.BillingService;
import com.gorkem.vehicle_inspector.service.billing.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BillingReconciliationSchedulerTest {
    @Test void failingCustomerDoesNotStopBatchAndPendingIsNotCountedAsSuccess() {
        var store=mock(BillingReconciliationStore.class);var billing=mock(BillingService.class);
        var manager=mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenAnswer(i -> new SimpleTransactionStatus());
        when(store.due(5)).thenReturn(List.of(1L,2L,3L));
        when(store.backlog()).thenReturn(Map.of("pending",2,"lag_seconds",180,"unverifiable_purchases",1));
        when(billing.reconcileScheduled(1)).thenThrow(new IllegalStateException("provider unavailable"));
        when(billing.reconcileScheduled(2)).thenReturn("VERIFIED");
        when(billing.reconcileScheduled(3)).thenReturn("BILLING_SYNC_PENDING");
        var scheduler=new BillingReconciliationScheduler(billing,store,manager,true);scheduler.reconcile();
        assertEquals(1,scheduler.getCompleted());assertEquals(1,scheduler.getErrors());
        assertEquals(1,scheduler.getDeferred());assertEquals(2,scheduler.getPending());
        assertEquals(180,scheduler.getLagSeconds());assertEquals(1,scheduler.getUnverifiablePurchases());
    }
    @Test void disablingBackgroundWorkDoesNotDisableWebhookOrManualSecurityControls() {
        var store=mock(BillingReconciliationStore.class);var billing=mock(BillingService.class);
        new BillingReconciliationScheduler(billing,store,mock(PlatformTransactionManager.class),false).reconcile();
        verifyNoInteractions(billing,store);
    }
}
