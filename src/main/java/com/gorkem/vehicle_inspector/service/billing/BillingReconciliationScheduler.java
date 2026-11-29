package com.gorkem.vehicle_inspector.service.billing;

import com.gorkem.vehicle_inspector.service.BillingService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.jmx.export.annotation.*;
import java.util.concurrent.atomic.LongAdder;

/** A single bounded batch on a dedicated Spring scheduling thread; database leases coordinate replicas. */
@Component
@ManagedResource(objectName="com.gorkem.vehicle_inspector:type=BillingReconciliation")
public class BillingReconciliationScheduler {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(BillingReconciliationScheduler.class);
    private final BillingService billing;
    private final BillingReconciliationStore store;
    private final TransactionTemplate tx;
    private final boolean enabled;
    private final LongAdder completed=new LongAdder(),errors=new LongAdder(),deferred=new LongAdder();
    private volatile long pending,lagSeconds,durationMillis,unverifiablePurchases;
    public BillingReconciliationScheduler(BillingService billing,BillingReconciliationStore store,
            PlatformTransactionManager manager,@Value("${application.billing.reconciliation.enabled:true}") boolean enabled) {
        this.billing=billing;this.store=store;this.tx=new TransactionTemplate(manager);this.enabled=enabled;
    }
    @Scheduled(fixedDelayString="${application.billing.reconciliation.delay-ms:60000}",
            initialDelayString="${application.billing.reconciliation.initial-delay-ms:60000}",scheduler="billingTaskScheduler")
    public void reconcile() {
        if(!enabled) return;
        long started=System.nanoTime(); int success=0,failed=0,waiting=0;
        try {
            tx.executeWithoutResult(s -> store.discover());
            var ids=tx.execute(s -> store.due(5));
            for(long id:ids) {
                if(System.nanoTime()-started>java.time.Duration.ofSeconds(45).toNanos()) break;
                try {
                    String outcome=billing.reconcileScheduled(id);
                    if(outcome.contains("PENDING")) { waiting++;deferred.increment(); }
                    else { success++;completed.increment(); }
                }
                catch(RuntimeException unavailable) { failed++;errors.increment(); }
            }
            var backlog=tx.execute(s -> store.backlog());
            pending=((Number)backlog.get("pending")).longValue();
            lagSeconds=Math.max(0,((Number)backlog.get("lag_seconds")).longValue());
            unverifiablePurchases=((Number)backlog.get("unverifiable_purchases")).longValue();
            durationMillis=(System.nanoTime()-started)/1_000_000;
            if(success>0 || failed>0 || waiting>0 || pending>0 || unverifiablePurchases>0)
                LOG.info("billing_reconciliation completed={} failed={} deferred={} pending={} lag_seconds={} metadata_pending={} duration_ms={}",success,failed,waiting,pending,lagSeconds,unverifiablePurchases,durationMillis);
        } catch(RuntimeException infrastructure) {
            errors.increment(); LOG.error("billing_reconciliation infrastructure_failure");
        }
    }
    @ManagedAttribute public long getCompleted() { return completed.sum(); }
    @ManagedAttribute public long getErrors() { return errors.sum(); }
    @ManagedAttribute public long getDeferred() { return deferred.sum(); }
    @ManagedAttribute public long getPending() { return pending; }
    @ManagedAttribute public long getLagSeconds() { return lagSeconds; }
    @ManagedAttribute public long getDurationMillis() { return durationMillis; }
    @ManagedAttribute public long getUnverifiablePurchases() { return unverifiablePurchases; }
}
