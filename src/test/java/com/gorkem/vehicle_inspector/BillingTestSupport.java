package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.service.BillingService;
import com.gorkem.vehicle_inspector.service.billing.BillingReconciliationStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import java.time.Instant;
import java.util.UUID;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Unit suites stub persistence; lease/version semantics are exercised by PostgreSQL tests. */
final class BillingTestSupport {
    static void unit(BillingService service) {
        var manager=mock(PlatformTransactionManager.class);
        lenient().when(manager.getTransaction(any())).thenAnswer(i -> new SimpleTransactionStatus());
        var store=mock(BillingReconciliationStore.class);
        lenient().when(store.claim(anyLong())).thenAnswer(i -> new BillingReconciliationStore.Attempt(i.getArgument(0),UUID.randomUUID(),0,Instant.now()));
        lenient().when(store.accept(any(),any())).thenReturn(true);
        ReflectionTestUtils.setField(service,"transactionManager",manager);
        ReflectionTestUtils.setField(service,"reconciliation",store);
    }
    static void persistence(BillingService service,PlatformTransactionManager manager,JdbcTemplate jdbc) {
        ReflectionTestUtils.setField(service,"transactionManager",manager);
        ReflectionTestUtils.setField(service,"billingJdbc",jdbc);
        ReflectionTestUtils.setField(service,"reconciliation",new BillingReconciliationStore(jdbc));
    }
}
