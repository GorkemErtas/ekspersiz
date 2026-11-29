package com.gorkem.vehicle_inspector.config;

import com.gorkem.vehicle_inspector.service.billing.BillingReconciliationStore;
import org.springframework.context.annotation.*;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.*;
import org.springframework.web.client.RestTemplate;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.Semaphore;

@Configuration
@org.springframework.context.annotation.EnableMBeanExport
public class RevenueCatHttpConfig {
    @Bean(name="taskScheduler")
    public ThreadPoolTaskScheduler taskScheduler() {
        var scheduler=new ThreadPoolTaskScheduler();scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("scheduled-");return scheduler;
    }
    @Bean(destroyMethod="close")
    public HttpClient revenueCatHttpClient() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }
    @Bean(name="billingTaskScheduler")
    public ThreadPoolTaskScheduler billingTaskScheduler() {
        var scheduler=new ThreadPoolTaskScheduler(); scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("billing-reconciliation-");
        scheduler.setWaitForTasksToCompleteOnShutdown(false);return scheduler;
    }
    @Bean(name="revenueCatRestTemplate")
    public RestTemplate revenueCatRestTemplate(BillingReconciliationStore store,PlatformTransactionManager manager,
            @org.springframework.beans.factory.annotation.Qualifier("revenueCatHttpClient") HttpClient client) {
        var factory=new JdkClientHttpRequestFactory(client);factory.setReadTimeout(Duration.ofSeconds(8));
        var http=new RestTemplate(factory);
        var tx=new TransactionTemplate(manager);
        tx.setTimeout(3);
        var permits=new Semaphore(2);
        http.getInterceptors().add((request,body,execution) -> {
            if(TransactionSynchronizationManager.isActualTransactionActive())
                throw new IllegalStateException("RevenueCat HTTP inside a database transaction");
            if(!permits.tryAcquire()) throw new java.io.IOException("Billing provider concurrency limit");
            boolean handedOff=false;
            try {
                for(int attempt=0;attempt<2;attempt++) {
                    boolean reserved=false;
                    for(int wait=0;wait<9 && !reserved;wait++) {
                        reserved=Boolean.TRUE.equals(tx.execute(s -> store.requestSlot(1000)));
                        if(!reserved) pause(250);
                    }
                    if(!reserved) throw new java.io.IOException("Billing provider rate limit");
                    try {
                        var response=execution.execute(request,body);
                        int status=response.getStatusCode().value();
                        if(status==429) {
                            long retry=60;
                            try { retry=Long.parseLong(response.getHeaders().getFirst("Retry-After")); }
                            catch(RuntimeException ignored) { /* v1 may omit this header */ }
                            long delay=retry;
                            tx.executeWithoutResult(s -> store.cooldown(delay));
                        }
                        if(attempt==0 && (status==500 || status==502 || status==503 || status==504)) {
                            response.close();pause(500);continue;
                        }
                        var released=new java.util.concurrent.atomic.AtomicBoolean();
                        var heldResponse=new org.springframework.http.client.ClientHttpResponse() {
                            public org.springframework.http.HttpStatusCode getStatusCode() throws java.io.IOException { return response.getStatusCode(); }
                            public String getStatusText() throws java.io.IOException { return response.getStatusText(); }
                            public org.springframework.http.HttpHeaders getHeaders() { return response.getHeaders(); }
                            public java.io.InputStream getBody() throws java.io.IOException { return response.getBody(); }
                            public void close() {
                                try { response.close(); }
                                finally { if(released.compareAndSet(false,true)) permits.release(); }
                            }
                        };
                        handedOff=true;
                        return heldResponse;
                    } catch(java.io.IOException unavailable) {
                        if(attempt==1) throw unavailable;
                        pause(500);
                    }
                }
                throw new java.io.IOException("Billing provider unavailable");
            } finally { if(!handedOff) permits.release(); }
        });
        return http;
    }
    private static void pause(long millis) throws java.io.IOException {
        try { Thread.sleep(millis); }
        catch(InterruptedException interrupted) { Thread.currentThread().interrupt();throw new java.io.IOException("Billing request interrupted"); }
    }
}
