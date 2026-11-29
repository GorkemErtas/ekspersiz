package com.gorkem.vehicle_inspector.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gorkem.vehicle_inspector.client.RevenueCatClient;
import com.gorkem.vehicle_inspector.client.RevenueCatCustomer;
import com.gorkem.vehicle_inspector.client.RevenueCatSubscription;
import com.gorkem.vehicle_inspector.client.RevenueCatPurchase;
import com.gorkem.vehicle_inspector.dto.response.BillingOverviewResponse;
import com.gorkem.vehicle_inspector.dto.response.BillingPlanResponse;
import com.gorkem.vehicle_inspector.dto.response.BillingStatusResponse;
import com.gorkem.vehicle_inspector.entity.*;
import com.gorkem.vehicle_inspector.exception.InvalidBillingWebhookException;
import com.gorkem.vehicle_inspector.exception.ResourceNotFoundException;
import com.gorkem.vehicle_inspector.repository.BillingSubscriptionRepository;
import com.gorkem.vehicle_inspector.repository.BillingWebhookEventRepository;
import com.gorkem.vehicle_inspector.repository.UserRepository;
import com.gorkem.vehicle_inspector.service.billing.BillingProduct;
import com.gorkem.vehicle_inspector.service.billing.BillingSandboxPolicy;
import com.gorkem.vehicle_inspector.service.billing.RevenueCatWebhookVerifier;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Service
public class BillingService {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(BillingService.class);
    @Autowired
    private CreditWalletService creditWallets;

    @Autowired
    private BillingSandboxPolicy sandboxPolicy = new BillingSandboxPolicy("");

    @Autowired
    private com.gorkem.vehicle_inspector.service.billing.BusinessBillingPolicy businessBilling;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate billingJdbc;

    @Autowired
    private com.gorkem.vehicle_inspector.client.RevenueCatPurchaseStateClient purchaseStates;

    @Autowired private org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Autowired private com.gorkem.vehicle_inspector.service.billing.BillingReconciliationStore reconciliation;
    private <T> T transaction(java.util.function.Supplier<T> work) {
        var tx=new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setTimeout(15);
        return tx.execute(status -> {
            if(billingJdbc!=null) billingJdbc.execute("SET LOCAL lock_timeout='3s'");
            return work.get();
        });
    }
    private void requireOutsideTransaction() {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("RevenueCat reconciliation must start outside a database transaction");
    }

    private final UserRepository userRepository;
    private final BillingSubscriptionRepository subscriptionRepository;
    private final BillingWebhookEventRepository webhookEventRepository;
    private final SubscriptionService subscriptionService;
    private final RevenueCatClient revenueCatClient;
    private final RevenueCatWebhookVerifier webhookVerifier;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final AnalysisCreditService analysisCreditService;

    @Autowired
    public BillingService(
            UserRepository userRepository,
            BillingSubscriptionRepository subscriptionRepository,
            BillingWebhookEventRepository webhookEventRepository,
            SubscriptionService subscriptionService,
            RevenueCatClient revenueCatClient,
            RevenueCatWebhookVerifier webhookVerifier,
            ObjectMapper objectMapper,
            Clock clock,
            AnalysisCreditService analysisCreditService
    ) {
        this.userRepository = userRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.webhookEventRepository = webhookEventRepository;
        this.subscriptionService = subscriptionService;
        this.revenueCatClient = revenueCatClient;
        this.webhookVerifier = webhookVerifier;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.analysisCreditService = analysisCreditService;
    }

    public BillingService(
            UserRepository userRepository,
            BillingSubscriptionRepository subscriptionRepository,
            BillingWebhookEventRepository webhookEventRepository,
            SubscriptionService subscriptionService,
            RevenueCatClient revenueCatClient,
            RevenueCatWebhookVerifier webhookVerifier,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this(userRepository, subscriptionRepository, webhookEventRepository,
                subscriptionService, revenueCatClient, webhookVerifier,
                objectMapper, clock, null);
    }

    @Transactional
    public BillingOverviewResponse getOverview(String email) {
        User user = requireUser(email);
        user.ensureBillingCustomerId();
        userRepository.save(user);
        return buildOverview(user);
    }

    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.NEVER)
    public BillingOverviewResponse sync(String email) {
        requireOutsideTransaction();
        String normalized=email.trim().toLowerCase(java.util.Locale.ROOT);
        var result=reconcileResult(normalized,false);
        return transaction(() -> buildOverview(userRepository.findByIdForUpdate(result.userId())
                .orElseThrow(() -> new ResourceNotFoundException("Kullanıcı bulunamadı.")),result.status()));
    }

    public String reconcileScheduled(long userId) {
        requireOutsideTransaction();
        String email=transaction(() -> userRepository.findById(userId).map(User::getEmail).orElse(null));
        return email==null?"USER_REMOVED":reconcile(email,true);
    }

    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.NEVER)
    public void processRevenueCatWebhook(String authorization,String signature,String rawBody) {
        requireOutsideTransaction();
        webhookVerifier.verify(authorization,signature,rawBody);
        List<String> emails=transaction(() -> registerWebhook(rawBody));
        for(String email:emails) {
            try { reconcile(email); }
            catch(RuntimeException unavailable) {
                // Event receipt and retry intent have committed. Never log provider payloads or identities.
                LOG.warn("Billing webhook accepted; reconciliation deferred");
            }
        }
    }

    private List<String> registerWebhook(String rawBody) {
        JsonNode event = parseEvent(rawBody);
        String eventId = requiredText(event, "id");

        String eventType = requiredText(event, "type");
        String appUserId = textOrNull(event.path("app_user_id"));
        String environment = textOrNull(event.path("environment"));
        if (!Set.of("PRODUCTION", "SANDBOX").contains(environment == null ? "" : environment)) {
            if (Set.of("TEST", "TRANSFER").contains(eventType)) environment = "CONTROL";
            else throw new InvalidBillingWebhookException("Ödeme ortamı eksik veya geçersiz.");
        }
        boolean sandbox = "SANDBOX".equals(environment);
        if (billingJdbc != null) {
            billingJdbc.execute("SET LOCAL lock_timeout='3s'");
            billingJdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", Object.class,
                    "billing-event:" + environment + ":" + eventId);
        }
        if (webhookEventRepository.existsByProviderEventIdAndEnvironmentIn(eventId, List.of(environment, "LEGACY"))) return List.of();

        String creditProduct = textOrNull(event.path("product_id"));
        boolean consumable = com.gorkem.vehicle_inspector.service.billing.CreditCatalog.find(creditProduct) != null
                || (creditProduct != null && Set.of("analysis_1", "analysis_3", "analysis_10").contains(creditProduct));
        if (billingJdbc!=null && !sandbox && Set.of("INITIAL_PURCHASE","RENEWAL").contains(eventType)
                && creditProduct!=null && BillingProduct.fromProductId(creditProduct).isPresent()) {
            String transaction=textOrNull(event.path("transaction_id")),original=textOrNull(event.path("original_transaction_id"));
            String store=textOrNull(event.path("store")); long purchased=event.path("purchased_at_ms").asLong(0);
            if (transaction!=null && original!=null && store!=null && purchased>0) {
                store=store.toLowerCase(java.util.Locale.ROOT);
                var at=java.sql.Timestamp.from(Instant.ofEpochMilli(purchased));
                billingJdbc.update("INSERT INTO credit_subscription_receipts(environment,store,transaction_id,original_transaction_id,product_id,purchased_at) VALUES ('PRODUCTION',?,?,?,?,?) ON CONFLICT DO NOTHING",
                        store,transaction,original,creditProduct,at);
                if (!Boolean.TRUE.equals(billingJdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM credit_subscription_receipts WHERE environment='PRODUCTION' AND store=? AND transaction_id=? AND original_transaction_id=? AND product_id=? AND purchased_at=?)",
                        Boolean.class,store,transaction,original,creditProduct,at)))
                    throw new InvalidBillingWebhookException("Abonelik dönem kimliği uyuşmuyor.");
            }
        }
        if (creditWallets != null && consumable && Set.of("NON_RENEWING_PURCHASE", "CANCELLATION", "REFUND_REVERSED").contains(eventType)) {
            // Only the exact authenticated provider customer may receive a consumable; never walk aliases.
            User buyer=userRepository.findByBillingCustomerIdForUpdate(appUserId).orElse(null);
            boolean refund = "CANCELLATION".equals(eventType);
            boolean purchase = "NON_RENEWING_PURCHASE".equals(eventType);
            // Refunds must still reach sandbox tombstones after authorization removal/deletion.
            // They can never address production or unclassified historical rows.
            if (sandbox && purchase && !sandboxPolicy.allowsPurchase(buyer, creditProduct)) return List.of();
            if (buyer==null && purchase)
                throw new InvalidBillingWebhookException("Satın alma müşterisi bulunamadı.");
            long purchasedMillis=event.path("purchased_at_ms").asLong(0);
            long eventMillis=event.path("event_timestamp_ms").asLong(0);
            if ("REFUND_REVERSED".equals(eventType) && eventMillis<=0)
                throw new InvalidBillingWebhookException("İade geri alma olayının zamanı eksik.");
            LocalDateTime purchasedAt=purchasedMillis>0?toLocalDateTime(Instant.ofEpochMilli(purchasedMillis)):null;
            if (eventMillis>0) {
                creditWallets.purchaseEvent(buyer,creditProduct,requiredText(event,"transaction_id"),
                        purchasedAt,eventType,sandbox,Instant.ofEpochMilli(eventMillis));
            } else {
                // Compatibility for older deliveries; these cannot overwrite newer ordered events.
                creditWallets.purchase(buyer,creditProduct,requiredText(event,"transaction_id"),purchasedAt,refund,sandbox);
            }
            if(buyer!=null) reconciliation.signal(buyer.getId(),eventInstant(event),!sandbox);
            reconciliation.metadata(new RevenueCatPurchase(creditProduct,requiredText(event,"transaction_id"),
                    purchasedMillis>0?Instant.ofEpochMilli(purchasedMillis):null,sandbox,
                    textOrNull(event.path("store"))==null?null:textOrNull(event.path("store")).toLowerCase(java.util.Locale.ROOT)),false);
            webhookEventRepository.save(new BillingWebhookEvent(eventId,eventType,appUserId,LocalDateTime.now(clock),environment));
            return List.of();
        }

        if (sandbox && !"TRANSFER".equals(eventType)) {
            // Never authorize by aliases or subscriber attributes. A webhook is a signal;
            // the canonical customer's current receipt is reverified via the secret API.
            User buyer = userRepository.findByBillingCustomerIdForUpdate(appUserId).orElse(null);
            if (buyer == null) return List.of();
            if (!sandboxPolicy.allows(buyer)
                    && (businessBilling == null || !businessBilling.sandboxSubscription(buyer))) return List.of();
            reconciliation.signal(buyer.getId(),eventInstant(event),false);
            webhookEventRepository.save(new BillingWebhookEvent(eventId, eventType, appUserId, LocalDateTime.now(clock), environment));
            return List.of(buyer.getEmail());
        }

        List<String> emails=new ArrayList<>();
        if (!"TEST".equals(eventType)) {
            List<User> users = findWebhookUsers(event);
            if ("NON_RENEWING_PURCHASE".equals(eventType)) {
                String productId = requiredText(event, "product_id");
                String transactionId = requiredText(event, "transaction_id");
                if (analysisCreditService != null) {
                    users.forEach(user -> analysisCreditService.grantPurchase(
                            user, productId, transactionId));
                }
            } else if ("CANCELLATION".equals(eventType)
                    && textOrNull(event.path("product_id")) != null
                    && textOrNull(event.path("product_id")).startsWith("analysis_")) {
                String productId = requiredText(event, "product_id");
                String transactionId = requiredText(event, "transaction_id");
                if (analysisCreditService != null) {
                    users.forEach(user -> analysisCreditService.revokePurchase(
                            user, productId, transactionId));
                }
            } else {
                for(User target:users) {
                    reconciliation.signal(target.getId(),eventInstant(event),!sandbox);
                    emails.add(target.getEmail());
                }
            }
        }

        webhookEventRepository.save(new BillingWebhookEvent(
                eventId,
                eventType,
                appUserId,
                LocalDateTime.now(clock),
                environment
        ));
        return emails;
    }

    private static String purchaseKey(RevenueCatPurchase purchase) {
        return (purchase.sandbox()?"SANDBOX:":"PRODUCTION:")+purchase.transactionId();
    }
    private Instant eventInstant(JsonNode event) {
        long millis=event.path("event_timestamp_ms").asLong(0);
        return millis>0?Instant.ofEpochMilli(millis):null;
    }
    private record Prepared(long userId,String customerId,com.gorkem.vehicle_inspector.service.billing.BillingReconciliationStore.Attempt attempt) {}
    private record Reconciled(long userId,String status) {}
    private String reconcile(String email) {
        return reconcile(email,false);
    }
    private String reconcile(String email,boolean dueOnly) {
        return reconcileResult(email,dueOnly).status();
    }
    private Reconciled reconcileResult(String email,boolean dueOnly) {
        Prepared prepared=transaction(() -> {
            User user=userRepository.findByEmailForUpdate(email).orElseThrow(() -> new ResourceNotFoundException("Kullanıcı bulunamadı."));
            String customerId=user.ensureBillingCustomerId(); userRepository.save(user);
            var attempt=dueOnly?reconciliation.claimDue(user.getId()):reconciliation.claim(user.getId());
            return new Prepared(user.getId(),customerId,attempt);
        });
        if(prepared.attempt()==null) {
            return new Reconciled(prepared.userId(),"BILLING_SYNC_PENDING");
        }
        try {
            long fetchStarted=System.nanoTime();
            RevenueCatCustomer customer=revenueCatClient.getCustomer(prepared.customerId());
            // Fetch only bounded, due consumable state proofs, including purchases absent after transfer.
            var targets=new java.util.LinkedHashMap<String,RevenueCatPurchase>();
            for(var p:transaction(() -> reconciliation.purchases(prepared.customerId()))) targets.put(purchaseKey(p),p);
            var needed=transaction(() -> reconciliation.requiredStates(customer.purchases()));
            for(var p:customer.purchases()) if(!p.refundStateKnown() && needed.contains(purchaseKey(p)+":"+p.productId())) targets.putIfAbsent(purchaseKey(p),p);
            var states=new java.util.HashMap<String,Boolean>();
            int calls=0; boolean pending=false,proofFailed=false;
            for(var p:targets.values()) {
                if(customer.observedAt()==null) { pending=true;continue; }
                if(System.nanoTime()-fetchStarted>java.time.Duration.ofSeconds(20).toNanos()) { pending=true;continue; }
                if(calls++>=3) { pending=true; continue; }
                try {
                    var state=purchaseStates.currentState(p);
                    if(state==null) throw new com.gorkem.vehicle_inspector.exception.BillingProviderException("Unverified purchase state",null);
                    states.put(purchaseKey(p),state==com.gorkem.vehicle_inspector.client.RevenueCatPurchaseStateClient.State.REFUNDED);
                }
                catch(com.gorkem.vehicle_inspector.exception.BillingProviderException unavailable) { pending=true;proofFailed=true; }
                transaction(() -> { reconciliation.attempted(p);return null; });
            }
            boolean partial=pending,providerFailure=proofFailed;
            String result=transaction(() -> {
                User user=userRepository.findByIdForUpdate(prepared.attempt().userId()).orElseThrow(() -> new ResourceNotFoundException("Kullanıcı bulunamadı."));
                if(!prepared.customerId().equals(user.getBillingCustomerId())) return null;
                if(!reconciliation.accept(prepared.attempt(),customer.observedAt())) return null;
                String status=persistCustomer(user,customer,prepared.attempt().startedAt(),states,targets,partial);
                boolean onlySandbox=(!customer.subscriptions().isEmpty() || !customer.purchases().isEmpty())
                        && customer.subscriptions().stream().allMatch(RevenueCatSubscription::sandbox)
                        && customer.purchases().stream().allMatch(RevenueCatPurchase::sandbox);
                if(onlySandbox) reconciliation.sandboxOnly(prepared.attempt());
                reconciliation.success(prepared.attempt(),partial,providerFailure);
                return status;
            });
            if(result==null) {
                transaction(() -> { reconciliation.failed(prepared.attempt(),true); return null; });
                return new Reconciled(prepared.attempt().userId(),"BILLING_SYNC_PENDING");
            }
            return new Reconciled(prepared.attempt().userId(),result);
        } catch(RuntimeException failure) {
            transaction(() -> { reconciliation.failed(prepared.attempt(),false); return null; });
            throw failure;
        }
    }

    private String persistCustomer(User user,RevenueCatCustomer customer,Instant syncStartedAt,
            java.util.Map<String,Boolean> verifiedStates,java.util.Map<String,RevenueCatPurchase> targets,boolean reconciliationPending) {
        String billingCustomerId=user.ensureBillingCustomerId();
        Instant now = clock.instant();

        boolean sandboxAllowed = businessBilling != null && businessBilling.allowsSandboxSubscription(user)
                && billingCustomerId.equals(customer.originalAppUserId());
        Optional<SelectedSubscription> selected = customer.subscriptions()
                .stream()
                .filter(subscription -> !subscription.sandbox() || (sandboxAllowed
                        && BillingProduct.fromProductId(subscription.productId()).orElse(null) == BillingProduct.BUSINESS))
                .map(subscription -> BillingProduct
                        .fromProductId(subscription.productId())
                        .map(product -> new SelectedSubscription(
                                product,
                                subscription
                        )))
                .flatMap(Optional::stream)
                .filter(item -> isActive(item.subscription(), now))
                // Any active real subscription wins over a test receipt, including legacy personal plans.
                .max(Comparator.<SelectedSubscription, Boolean>comparing(item -> !item.subscription().sandbox())
                        .thenComparingInt(item -> item.product().getPlan().ordinal())
                        .thenComparing(item -> item.subscription().accessEndsAt()));

        BillingSubscription billingSubscription = subscriptionRepository
                .findByUserId(user.getId())
                .orElseGet(() -> new BillingSubscription(user));

        if (selected.isPresent()) {
            applyActiveSubscription(
                    user,
                    billingSubscription,
                    selected.get(),
                    customer.managementUrl()
            );
        } else {
            expireSubscription(
                    user,
                    billingSubscription,
                    customer.managementUrl()
            );
        }

        userRepository.save(user);
        subscriptionRepository.save(billingSubscription);
        // Authorization and wallets use JDBC in this same transaction; expose the verified source before reading it.
        subscriptionRepository.flush();
        if (creditWallets != null) {
            // Take all receipt transaction locks before touching any wallet/shared period.
            // A concurrent refund on an aliased customer's original wallet must not invert this order.
            var purchases=new java.util.LinkedHashMap<String,RevenueCatPurchase>();
            for(var p:targets.values()) if(verifiedStates.containsKey(purchaseKey(p))) purchases.put(purchaseKey(p),p);
            for(var p:customer.purchases()) purchases.put((p.sandbox()?"SANDBOX:":"PRODUCTION:")+p.transactionId(),p);
            creditWallets.lockPurchases(purchases.values().stream().map(RevenueCatPurchase::transactionId).toList());
            if (selected.isPresent()) creditWallets.refreshSubscription(user);
            for (RevenueCatPurchase purchase : purchases.values()) {
                if (purchase.sandbox() && !purchase.refunded()
                        && !sandboxPolicy.allowsPurchase(user,purchase.productId())) continue;
                boolean proven=verifiedStates.containsKey(purchaseKey(purchase));
                if (proven) {
                    // The v2 read follows v1 and can repair a historical refund still present there.
                    creditWallets.reconcilePurchaseState(user,purchase.productId(),purchase.transactionId(),
                            toLocalDateTime(purchase.purchasedAt()),purchase.sandbox(),customer.observedAt(),syncStartedAt,
                            verifiedStates.get(purchaseKey(purchase)));
                } else if (purchase.refunded() && purchase.refundedAt()!=null) {
                    creditWallets.purchaseEvent(user,purchase.productId(),purchase.transactionId(),
                            toLocalDateTime(purchase.purchasedAt()),"CANCELLATION",purchase.sandbox(),purchase.refundedAt());
                } else if (purchase.refundStateKnown()) {
                    creditWallets.reconcilePurchaseState(user,purchase.productId(),purchase.transactionId(),
                            toLocalDateTime(purchase.purchasedAt()),purchase.sandbox(),customer.observedAt(),syncStartedAt,
                            purchase.refunded());
                } else {
                    creditWallets.purchase(user,purchase.productId(),purchase.transactionId(),
                            toLocalDateTime(purchase.purchasedAt()),purchase.refunded(),purchase.sandbox());
                }
                reconciliation.metadata(purchase,proven || purchase.refundStateKnown());
            }
        }
        boolean sandboxRejected = customer.subscriptions().stream()
                .anyMatch(subscription -> subscription.sandbox()
                        && isActive(subscription, now)
                        && !(sandboxAllowed && BillingProduct.fromProductId(subscription.productId()).orElse(null) == BillingProduct.BUSINESS)
                        && BillingProduct.fromProductId(subscription.productId())
                            .map(product -> selected.isEmpty()
                                    || product.getPlan().ordinal() > selected.get().product().getPlan().ordinal())
                            .orElse(false));
        if (reconciliationPending) LOG.warn("RevenueCat purchase reconciliation pending; existing refund state retained");
        return sandboxRejected ? "SANDBOX_REJECTED" : reconciliationPending ? "PURCHASE_RECONCILIATION_PENDING"
                : selected.isPresent() ? "VERIFIED" : "NO_ACTIVE_SUBSCRIPTION";
    }

    private void applyActiveSubscription(
            User user,
            BillingSubscription billingSubscription,
            SelectedSubscription selected,
            String managementUrl
    ) {
        RevenueCatSubscription providerSubscription =
                selected.subscription();
        boolean samePeriod=providerSubscription.purchasedAt().equals(billingSubscription.getPeriodPurchasedAt())
                && providerSubscription.productId().equals(billingSubscription.getProductId())
                && providerSubscription.sandbox()==billingSubscription.isSandbox()
                && java.util.Objects.equals(providerSubscription.store(),billingSubscription.getStore());
        String transactionId=providerSubscription.storeTransactionId();
        String originalId=providerSubscription.originalTransactionId();
        if (samePeriod && transactionId==null) transactionId=billingSubscription.getStoreTransactionId();
        if (samePeriod && originalId==null) originalId=billingSubscription.getOriginalTransactionId();
        if (creditWallets!=null && !providerSubscription.sandbox()
                && (transactionId==null || transactionId.isBlank() || providerSubscription.store()==null || providerSubscription.store().isBlank()))
            throw new com.gorkem.vehicle_inspector.exception.BillingProviderException(
                    "Aboneliğin mağaza işlem kimliği doğrulanamadı. Mevcut kredi haklarınız korunuyor; lütfen yeniden kontrol edin.",null);
        LocalDateTime startedAt = toLocalDateTime(
                providerSubscription.purchasedAt()
        );
        LocalDateTime endsAt = toLocalDateTime(
                providerSubscription.accessEndsAt()
        );
        BillingSubscriptionStatus status =
                providerSubscription.billingIssue()
                        ? BillingSubscriptionStatus.BILLING_ISSUE
                        : providerSubscription.autoRenewing()
                        ? BillingSubscriptionStatus.ACTIVE
                        : BillingSubscriptionStatus.CANCELLED;

        user.setSubscriptionPlan(selected.product().getPlan());
        user.setSubscriptionStartedAt(startedAt);
        user.setSubscriptionExpiresAt(endsAt);

        billingSubscription.update(
                providerSubscription.productId(),
                status,
                providerSubscription.store(),
                providerSubscription.autoRenewing(),
                providerSubscription.sandbox(),
                startedAt,
                endsAt,
                managementUrl,
                LocalDateTime.now(clock)
        );
        billingSubscription.updateTransactionIdentity(transactionId,originalId,providerSubscription.purchasedAt());
    }

    private void expireSubscription(
            User user,
            BillingSubscription billingSubscription,
            String managementUrl
    ) {
        user.setSubscriptionPlan(SubscriptionPlan.FREE);
        user.setSubscriptionStartedAt(null);
        user.setSubscriptionExpiresAt(null);

        billingSubscription.update(
                billingSubscription.getProductId(),
                BillingSubscriptionStatus.EXPIRED,
                billingSubscription.getStore(),
                false,
                billingSubscription.isSandbox(),
                billingSubscription.getCurrentPeriodStartedAt(),
                billingSubscription.getCurrentPeriodEndsAt(),
                managementUrl,
                LocalDateTime.now(clock)
        );
    }

    private boolean isActive(
            RevenueCatSubscription subscription,
            Instant now
    ) {
        if (subscription.refunded() || subscription.purchasedAt() == null) {
            return false;
        }

        Instant accessEndsAt = subscription.accessEndsAt();
        return accessEndsAt != null && accessEndsAt.isAfter(now);
    }

    private BillingOverviewResponse buildOverview(User user) {
        return buildOverview(user, "NOT_CHECKED");
    }

    private BillingOverviewResponse buildOverview(User user, String verification) {
        BillingSubscription billingSubscription = subscriptionRepository
                .findByUserId(user.getId())
                .orElse(null);
        SubscriptionPlan effectivePlan =
                subscriptionService.getEffectivePlan(user);
        BillingSubscriptionStatus effectiveStatus =
                billingSubscription == null ? BillingSubscriptionStatus.NONE
                    : effectivePlan == SubscriptionPlan.FREE
                        ? BillingSubscriptionStatus.EXPIRED
                        : billingSubscription.getStatus();

        BillingStatusResponse status = new BillingStatusResponse(
                user.ensureBillingCustomerId(),
                effectivePlan,
                effectiveStatus,
                billingSubscription == null
                        ? null
                        : billingSubscription.getProductId(),
                effectivePlan != SubscriptionPlan.FREE
                        && billingSubscription != null
                        && billingSubscription.isAutoRenewing(),
                billingSubscription != null
                        && billingSubscription.isSandbox(),
                billingSubscription == null
                        ? user.getSubscriptionExpiresAt()
                        : billingSubscription.getCurrentPeriodEndsAt(),
                billingSubscription == null
                        ? null
                        : billingSubscription.getManagementUrl(),
                billingSubscription == null
                        ? null
                        : billingSubscription.getLastSyncedAt(),
                verification
        );

        return new BillingOverviewResponse(status, catalog());
    }

    private List<BillingPlanResponse> catalog() {
        List<BillingPlanResponse> plans = new ArrayList<>();
        plans.add(new BillingPlanResponse(
                SubscriptionPlan.FREE,
                "Kişisel kredi hesabı",
                "Süresiz kredi paketleriyle kullandığınız kadar ödeyin",
                null,
                null,
                BigDecimal.ZERO,
                "TRY",
                false,
                List.of("1 aktif araç", "Uygun cihaz ve hesaplara bir kez 1 analiz + 2 asistan kredisi")
        ));

        for (BillingProduct product : BillingProduct.values()) {
            if (creditWallets != null && product.getPlan() != SubscriptionPlan.BUSINESS) continue;
            plans.add(new BillingPlanResponse(
                    product.getPlan(),
                    product.getTitle(),
                    product.getDescription(),
                    product.getProductId(),
                    product.getPackageIdentifier(),
                    product.getFallbackMonthlyPrice(),
                    "TRY",
                    product.isHighlighted(),
                    product.getFeatures()
            ));
        }

        return List.copyOf(plans);
    }

    private List<User> findWebhookUsers(JsonNode event) {
        Set<String> candidates = new LinkedHashSet<>();
        addCandidate(candidates, event.path("app_user_id"));
        addCandidate(candidates, event.path("original_app_user_id"));
        addCandidates(candidates, event.path("aliases"));
        addCandidates(candidates, event.path("transferred_from"));
        addCandidates(candidates, event.path("transferred_to"));

        return candidates.stream().sorted()
                .map(userRepository::findByBillingCustomerIdForUpdate)
                .flatMap(Optional::stream)
                .collect(
                        java.util.stream.Collectors.collectingAndThen(
                                java.util.stream.Collectors.toMap(
                                        User::getId,
                                        user -> user,
                                        (first, ignored) -> first,
                                        java.util.LinkedHashMap::new
                                ),
                                users -> List.copyOf(users.values())
                        )
                );
    }

    private void addCandidates(Set<String> candidates, JsonNode values) {
        if (!values.isArray()) {
            return;
        }

        values.forEach(value -> addCandidate(candidates, value));
    }

    private void addCandidate(Set<String> candidates, JsonNode value) {
        String candidate = textOrNull(value);

        if (candidate != null) {
            candidates.add(candidate);
        }
    }

    private JsonNode parseEvent(String rawBody) {
        try {
            JsonNode event = objectMapper.readTree(rawBody).path("event");

            if (!event.isObject()) {
                throw new InvalidBillingWebhookException(
                        "Ödeme webhook gövdesi geçersiz."
                );
            }

            return event;
        } catch (JsonProcessingException exception) {
            throw new InvalidBillingWebhookException(
                    "Ödeme webhook gövdesi geçersiz."
            );
        }
    }

    private String requiredText(JsonNode node, String fieldName) {
        String value = textOrNull(node.path(fieldName));

        if (value == null) {
            throw new InvalidBillingWebhookException(
                    "Ödeme webhook alanı eksik: " + fieldName
            );
        }

        return value;
    }

    private String textOrNull(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }

        String value = node.asText();
        return value.isBlank() ? null : value;
    }

    private LocalDateTime toLocalDateTime(Instant instant) {
        return instant == null
                ? null
                : LocalDateTime.ofInstant(instant, clock.getZone());
    }

    private User requireUser(String email) {
        return userRepository.findByEmail(email.trim().toLowerCase())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Kullanıcı bulunamadı."
                ));
    }

    private record SelectedSubscription(
            BillingProduct product,
            RevenueCatSubscription subscription
    ) {
    }
}
