package com.gorkem.vehicle_inspector.service;

import com.gorkem.vehicle_inspector.entity.SubscriptionPlan;
import com.gorkem.vehicle_inspector.entity.User;
import com.gorkem.vehicle_inspector.exception.InsufficientAnalysisCreditException;
import com.gorkem.vehicle_inspector.service.billing.CreditCatalog;
import com.gorkem.vehicle_inspector.service.billing.BillingSandboxPolicy;
import com.gorkem.vehicle_inspector.service.billing.SubscriptionPeriodCredits;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;

/** Short database transactions only; no network or inference work while holding wallet locks. */
@Service
public class CreditWalletService {
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final BillingSandboxPolicy sandboxPolicy;
    private final SubscriptionPeriodCredits subscriptionPeriods;
    public CreditWalletService(JdbcTemplate jdbc, Clock clock) { this(jdbc, clock, new BillingSandboxPolicy("")); }
    @Autowired
    public CreditWalletService(JdbcTemplate jdbc, Clock clock, BillingSandboxPolicy sandboxPolicy) {
        this.jdbc=jdbc; this.clock=clock; this.sandboxPolicy=sandboxPolicy;
        this.subscriptionPeriods=new SubscriptionPeriodCredits(jdbc);
    }
    public record Balance(long permanent, long periodic, long available, long debt, LocalDateTime periodEndsAt) {}
    public record Account(String id, boolean canPurchase, Map<String,Balance> balances,
                          long usedSlots, long totalSlots) {}
    public record Reservation(UUID token, boolean completed) {}
    private LocalDateTime now() { return LocalDateTime.now(clock); }
    private static LocalDateTime date(Object value) { return value == null ? null : ((Timestamp)value).toLocalDateTime(); }
    private static long number(Map<String,Object> row, String key) { return ((Number)row.get(key)).longValue(); }

    private String accountId(User user) { return "user:" + user.getId(); }

    @Transactional
    public void refreshSubscription(User user) {
        lock(accountId(user));
    }

    @Transactional
    public void lockPurchases(List<String> transactions) {
        jdbc.execute("SET LOCAL lock_timeout='3s'");
        for(String transaction:transactions.stream().filter(Objects::nonNull).distinct().sorted().toList()) {
            jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",Object.class,"purchase:"+transaction);
        }
    }

    private SubscriptionPlan lock(String account) {
        jdbc.execute("SET LOCAL lock_timeout='3s'");
        if (!account.startsWith("user:")) throw new IllegalStateException("Geçersiz kredi hesabı.");
        long id=Long.parseLong(account.substring("user:".length()));
        jdbc.update("INSERT INTO credit_accounts(id,user_id) VALUES (?,?) ON CONFLICT DO NOTHING",account,id);
        jdbc.queryForObject("SELECT id FROM credit_accounts WHERE id=? FOR UPDATE",String.class,account);
        for (String resource:List.of("ANALYSIS","ASSISTANT","SLOT"))
            jdbc.update("INSERT INTO credit_wallets(account_id,resource) VALUES (?,?) ON CONFLICT DO NOTHING",account,resource);
        SubscriptionPlan plan = refreshPeriod(account, id);
        for (var reservation:jdbc.queryForList("SELECT * FROM credit_reservations WHERE account_id=? AND state='RESERVED' AND expires_at<=?",account,now()))
            releaseLocked(reservation);
        return plan;
    }

    private SubscriptionPlan refreshPeriod(String account, long id) {
        String sql = """
                SELECT u.subscription_plan, u.subscription_started_at, u.subscription_expires_at, u.billing_customer_id,
                       s.store, s.product_id, s.store_transaction_id, s.original_transaction_id, s.period_purchased_at, s.sandbox
                FROM users u LEFT JOIN billing_subscriptions s ON s.user_id=u.id WHERE u.id=?
                """;
        var users=jdbc.queryForList(sql,id);
        jdbc.update("UPDATE credit_wallets SET period_active=FALSE WHERE account_id=?",account);
        if (users.isEmpty()) return SubscriptionPlan.FREE;
        var owner=users.getFirst();
        var start=date(owner.get("subscription_started_at"));
        var end=date(owner.get("subscription_expires_at"));
        var plan = SubscriptionPlan.valueOf((String) owner.get("subscription_plan"));
        if (plan == SubscriptionPlan.FREE || Boolean.TRUE.equals(owner.get("sandbox"))
                || end == null || !end.isAfter(now())) return SubscriptionPlan.FREE;
        if (start == null) return plan;
        for (String resource:List.of("ANALYSIS","ASSISTANT")) {
            var wallet=jdbc.queryForMap("SELECT * FROM credit_wallets WHERE account_id=? AND resource=?",account,resource);
            var savedStart=date(wallet.get("period_start"));
            if (savedStart!=null && savedStart.isAfter(start)) continue;
            int amount = resource.equals("ANALYSIS") ? plan.monthlyAnalyses()
                    : plan.dailyAssistantQuestions() * Math.max(1, (int) java.time.temporal.ChronoUnit.DAYS.between(start, end));
            var period=subscriptionPeriods.bind(account,resource,wallet,owner,start,amount,now());
            if (period!=null) {
                jdbc.update("UPDATE credit_wallets SET periodic=?,period_start=?,period_end=?,subscription_period_key=?,period_active=TRUE WHERE account_id=? AND resource=?",
                        period.remaining(),start,end,period.key(),account,resource);
            } else if (start.equals(savedStart) && start.equals(date(wallet.get("legacy_period_start")))) {
                // Existing issued credits remain usable without inventing historical receipt identity.
                jdbc.update("UPDATE credit_wallets SET period_end=?,period_active=TRUE WHERE account_id=? AND resource=?",end,account,resource);
            }
        }
        return plan;
    }

    @Transactional
    public Account account(User user) {
        String id=accountId(user);
        int base = lock(id).vehicleSlots();
        Map<String,Balance> balances=new LinkedHashMap<>();
        for (var row:jdbc.queryForList("SELECT * FROM credit_wallets WHERE account_id=?",id)) {
            long p=number(row,"permanent"),period=spendablePeriodic(row),debt=number(row,"debt");
            balances.put((String)row.get("resource"),new Balance(p,period,Math.max(0,p+period-debt),debt,date(row.get("period_end"))));
        }
        long used=jdbc.queryForObject("SELECT COUNT(*) FROM vehicles WHERE NOT archived AND user_id=?",Long.class,user.getId());
        return new Account(id,true,Map.copyOf(balances),used,base+balances.get("SLOT").available());
    }

    @Transactional
    public long validateSlots(User user) {
        var account=account(user);
        if (account.usedSlots()>=account.totalSlots()) throw new IllegalStateException(
                "Araç kapasitesi dolu ("+account.usedSlots()+"/"+account.totalSlots()+"). Krediler ve Paketler ekranından araç slotu satın alın.");
        return account.usedSlots();
    }

    @Transactional
    public Reservation reserve(User user, String resource, String operationKey, String requestHash) {
        jdbc.execute("SET LOCAL lock_timeout='3s'");
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",Object.class,"credit-user:"+user.getId());
        if (!Set.of("ANALYSIS","ASSISTANT").contains(resource) || operationKey==null || operationKey.length()>160)
            throw new IllegalArgumentException("Geçersiz kredi işlemi.");
        String account=accountId(user);
        lock(account);
        // Serialize duplicate requests, including a retry after an expired lease.
        var existing=jdbc.queryForList("SELECT * FROM credit_reservations WHERE account_id=? AND resource=? AND operation_key=? AND state<>'RELEASED'",account,resource,operationKey);
        if (!existing.isEmpty()) {
            var r=existing.getFirst();
            if (number(r,"user_id")!=user.getId() || !requestHash.equals(r.get("request_hash")))
                throw new IllegalStateException("İstek anahtarı farklı bir işlemde kullanıldı.");
            if ("COMPLETED".equals(r.get("state"))) return new Reservation((UUID)r.get("token"),true);
            if ("RESERVED".equals(r.get("state"))) throw new IllegalStateException("İşleminiz devam ediyor. Lütfen bekleyin.");
        }
        Long active=jdbc.queryForObject("SELECT COUNT(*) FROM credit_reservations WHERE user_id=? AND state='RESERVED' AND expires_at>?",Long.class,user.getId(),now());
        if (active!=null && active>0) throw new IllegalStateException("Devam eden işleminiz tamamlandıktan sonra tekrar deneyin.");
        var wallet=jdbc.queryForMap("SELECT * FROM credit_wallets WHERE account_id=? AND resource=?",account,resource);
        if (number(wallet,"permanent")+spendablePeriodic(wallet)-number(wallet,"debt")<1)
            throw new InsufficientAnalysisCreditException(resource.equals("ANALYSIS")
                    ? "Hasar analiz krediniz yetersiz. Krediler ve Paketler ekranından kredi alın."
                    : "AI Asistan krediniz yetersiz. Krediler ve Paketler ekranından kredi alın.");
        int periodic=spendablePeriodic(wallet)>0?1:0,permanent=1-periodic;
        String periodKey=periodic>0?(String)wallet.get("subscription_period_key"):null;
        if (periodKey!=null) subscriptionPeriods.reserve(periodKey,resource);
        UUID token=UUID.randomUUID();
        jdbc.update("UPDATE credit_wallets SET permanent=permanent-?,periodic=periodic-? WHERE account_id=? AND resource=?",permanent,periodic,account,resource);
        jdbc.update("INSERT INTO credit_reservations(token,account_id,user_id,resource,operation_key,request_hash,permanent,periodic,period_start,state,expires_at,subscription_period_key) VALUES (?,?,?,?,?,?,?,?,?,'RESERVED',?,?)",
                token,account,user.getId(),resource,operationKey,requestHash,permanent,periodic,wallet.get("period_start"),now().plusMinutes(10),periodKey);
        return new Reservation(token,false);
    }

    private Map<String,Object> owned(User user, UUID token) {
        String account = accountId(user);
        lock(account);
        var rows = jdbc.queryForList("SELECT * FROM credit_reservations WHERE token=? AND user_id=? AND account_id=?",
                token, user.getId(), account);
        if (rows.isEmpty()) throw new IllegalStateException("Kredi rezervasyonu bulunamadı.");
        return rows.getFirst();
    }

    @Transactional
    public void complete(User user, UUID token) {
        var r=owned(user,token);
        if ("COMPLETED".equals(r.get("state"))) return;
        if (!"RESERVED".equals(r.get("state")) || !date(r.get("expires_at")).isAfter(now()))
            throw new IllegalStateException("İşlem zaman aşımına uğradı; kredi iade edildi. Tekrar deneyin.");
        jdbc.update("UPDATE credit_reservations SET state='COMPLETED' WHERE token=?",token);
        jdbc.update("INSERT INTO credit_events(event_key,account_id,resource,amount,reason) VALUES (?,?,?,-1,'CONSUMPTION') ON CONFLICT DO NOTHING",
                "consume:"+token,r.get("account_id"),r.get("resource"));
    }

    @Transactional
    public void assertReservation(User user,UUID token) {
        var r=owned(user,token);
        if (!"RESERVED".equals(r.get("state")) || !date(r.get("expires_at")).isAfter(now()))
            throw new IllegalStateException("Kredi rezervasyonunun süresi doldu. Lütfen tekrar deneyin.");
    }

    @Transactional
    public void completeWithResponse(User user,UUID token,String response) {
        complete(user,token);
        jdbc.update("UPDATE credit_reservations SET response_json=? WHERE token=? AND user_id=?",response,token,user.getId());
    }

    @Transactional(readOnly=true)
    public String response(User user,UUID token) {
        return jdbc.queryForObject("SELECT response_json FROM credit_reservations WHERE token=? AND user_id=? AND account_id=? AND state='COMPLETED'",
                String.class,token,user.getId(),accountId(user));
    }

    @Transactional
    public void release(User user, UUID token) {
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM credit_reservations WHERE token=? AND user_id=?)",Boolean.class,token,user.getId())))
            releaseLocked(owned(user,token));
    }

    @Transactional(readOnly=true)
    public boolean reservationActive(User user,UUID token) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM credit_reservations WHERE token=? AND user_id=? AND account_id=? AND state='RESERVED' AND expires_at>?)",Boolean.class,token,user.getId(),accountId(user),now()));
    }

    private void releaseLocked(Map<String,Object> r) {
        if (!"RESERVED".equals(r.get("state"))) return;
        String periodKey=(String)r.get("subscription_period_key");
        if (periodKey!=null) subscriptionPeriods.lockPeriod(periodKey,(String)r.get("resource"));
        // A shared-period expiry sweep may have released it while this account waited.
        if (jdbc.update("UPDATE credit_reservations SET state='RELEASED' WHERE token=? AND state='RESERVED'",r.get("token"))==0) return;
        if (periodKey!=null) subscriptionPeriods.restore(periodKey,(String)r.get("resource"),number(r,"periodic"));
        jdbc.update("UPDATE credit_wallets SET permanent=permanent+?,periodic=periodic+CASE WHEN period_start=? AND subscription_period_key IS NOT DISTINCT FROM ? THEN ? ELSE 0 END WHERE account_id=? AND resource=?",
                r.get("permanent"),r.get("period_start"),periodKey,r.get("periodic"),r.get("account_id"),r.get("resource"));
    }

    private long spendablePeriodic(Map<String,Object> wallet) {
        var end=date(wallet.get("period_end"));
        return Boolean.TRUE.equals(wallet.get("period_active")) && end!=null && end.isAfter(now())
                ? number(wallet,"periodic") : 0;
    }

    @Transactional
    public UUID preparePurchase(User user, String productId) {
        var product=CreditCatalog.find(productId);
        if (product==null) throw new IllegalArgumentException("Ürün bulunamadı.");
        String account=accountId(user);
        lock(account);
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO credit_purchase_intents(id,customer_id,product_id,account_id,created_at,expires_at) VALUES (?,?,?,?,?,?)",id,user.ensureBillingCustomerId(),productId,account,now(),now().plusDays(30));
        return id;
    }

    @Transactional
    public void purchase(User user, String productId, String transactionId, LocalDateTime purchasedAt, boolean refund) {
        purchase(user, productId, transactionId, purchasedAt, refund, false);
    }

    /** Environment comes exclusively from authenticated RevenueCat webhook/API data. */
    @Transactional
    public void purchase(User user, String productId, String transactionId, LocalDateTime purchasedAt, boolean refund, boolean sandbox) {
        applyPurchase(user,productId,transactionId,purchasedAt,
                refund?"CANCELLATION":"NON_RENEWING_PURCHASE",sandbox,null);
    }

    @Transactional
    public void purchaseEvent(User user, String productId, String transactionId, LocalDateTime purchasedAt,
            String eventType, boolean sandbox, java.time.Instant eventAt) {
        if (!Set.of("NON_RENEWING_PURCHASE","CANCELLATION","REFUND_REVERSED").contains(eventType)
                || ("REFUND_REVERSED".equals(eventType) && eventAt==null))
            throw new IllegalArgumentException("Satın alma durum olayı veya zamanı geçersiz.");
        applyPurchase(user,productId,transactionId,purchasedAt,eventType,sandbox,eventAt);
    }

    /** A dated current API snapshot may repair a missed reversal, but never a state recorded during its fetch. */
    @Transactional
    public void reconcilePurchase(User user,String productId,String transactionId,LocalDateTime purchasedAt,
            boolean sandbox,java.time.Instant observedAt,java.time.Instant syncStartedAt) {
        reconcilePurchaseState(user,productId,transactionId,purchasedAt,sandbox,observedAt,syncStartedAt,false);
    }

    /** Both missed refunds and reversals require a current, fenced provider proof. */
    @Transactional
    public void reconcilePurchaseState(User user,String productId,String transactionId,LocalDateTime purchasedAt,
            boolean sandbox,java.time.Instant observedAt,java.time.Instant syncStartedAt,boolean refunded) {
        if(observedAt==null || syncStartedAt==null) return;
        if (!CreditCatalog.isConsumable(productId)) return;
        if (sandbox && !sandboxPolicy.allowsPurchase(user,productId)) return;
        // Remember whether this is a newly attributed purchase: its grant and refund must be atomic.
        lockPurchases(java.util.List.of(transactionId));
        boolean existed=Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM credit_purchases WHERE transaction_id=? AND environment IN (?,'LEGACY'))",
                Boolean.class,transactionId,sandbox?"SANDBOX":"PRODUCTION"));
        applyPurchase(user,productId,transactionId,purchasedAt,"NON_RENEWING_PURCHASE",sandbox,null);
        var rows=jdbc.queryForList("SELECT * FROM credit_purchases WHERE transaction_id=? AND environment IN (?, 'LEGACY') ORDER BY environment='LEGACY' DESC",
                transactionId,sandbox?"SANDBOX":"PRODUCTION");
        if (rows.isEmpty()) return;
        var old=rows.getFirst();
        if (!Objects.equals(productId,old.get("product_id"))) return;
        if (sandbox && "LEGACY".equals(old.get("environment"))) return;
        var last=(Timestamp)old.get("state_event_at");
        var snapshot=(Timestamp)old.get("state_snapshot_at");
        if (old.get("account_id")!=null
                && (!existed || !((Timestamp)old.get("state_recorded_at")).toInstant().isAfter(syncStartedAt))
                && (snapshot==null || observedAt.isAfter(snapshot.toInstant()))
                && (last==null || observedAt.isAfter(last.toInstant())))
            applyPurchaseState(old,refunded?"API_REFUNDED":"API_RECONCILED",observedAt);
    }

    private void applyPurchase(User user, String productId, String transactionId, LocalDateTime purchasedAt,
            String eventType, boolean sandbox, java.time.Instant eventAt) {
        boolean purchase="NON_RENEWING_PURCHASE".equals(eventType);
        boolean refund="CANCELLATION".equals(eventType);
        if (sandbox && purchase && !sandboxPolicy.allowsPurchase(user, productId)) return;
        String environment = sandbox ? "SANDBOX" : "PRODUCTION";
        jdbc.execute("SET LOCAL lock_timeout='3s'");
        var product=CreditCatalog.find(productId);
        int legacy=CreditCatalog.legacyQuantity(productId);
        if (product==null && legacy==0) return;
        if (transactionId==null || transactionId.isBlank()) throw new IllegalArgumentException("Satın alma işlem kimliği eksik.");
        // PostgreSQL transaction lock makes global transaction ownership independent of the current account.
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",Object.class,"purchase:"+transactionId);
        // Keep the raw-ID lock across environments to serialize legacy collision checks too.
        var legacyRows=jdbc.queryForList("SELECT * FROM credit_purchases WHERE transaction_id=? AND environment='LEGACY'",transactionId);
        if (sandbox && !legacyRows.isEmpty()) return;
        var existing=legacyRows.isEmpty()
                ? jdbc.queryForList("SELECT * FROM credit_purchases WHERE transaction_id=? AND environment=?",transactionId,environment)
                : legacyRows;
        Map<String,Object> old=existing.isEmpty()?null:existing.getFirst();
        if (old!=null) {
            if (!productId.equals(old.get("product_id"))) throw new IllegalStateException("Satın alma ürünü uyuşmuyor.");
            if (!purchase) {
                applyPurchaseState(old,eventType,eventAt);
                return;
            }
            if (old.get("account_id")!=null || !Boolean.TRUE.equals(old.get("attribution_pending"))) return;
        }
        if (!purchase) {
            var installed=jdbc.queryForObject("SELECT installed_at FROM credit_subscription_cutover WHERE singleton",Timestamp.class);
            boolean pending=purchasedAt!=null && purchasedAt.atZone(clock.getZone()).toInstant().isAfter(installed.toInstant());
            jdbc.update("INSERT INTO credit_purchases(transaction_id,product_id,refunded,environment,state_event_at,state_event_type,attribution_pending) VALUES (?,?,?,?,?,?,?)",
                    transactionId,productId,refund,environment,eventAt==null?null:Timestamp.from(eventAt),eventType,pending);
            return;
        }
        if (user==null) throw new IllegalArgumentException("Satın alma müşterisi bulunamadı.");
        String account=accountId(user);
        if (product!=null) {
            if (purchasedAt==null) throw new IllegalStateException("Satın alım tarihi eksik.");
            var intents=jdbc.queryForList("SELECT account_id FROM credit_purchase_intents WHERE customer_id=? AND product_id=? AND created_at<=? AND expires_at>=? ORDER BY created_at DESC LIMIT 1",user.ensureBillingCustomerId(),productId,purchasedAt,purchasedAt);
            // Unattributed purchases stay unconfirmed; a foreign restore must not block
            // synchronizing subsequent purchases or subscription status for this customer.
            if (intents.isEmpty() || !account.equals(intents.getFirst().get("account_id"))) return;
        }
        String resource=product==null?"ANALYSIS":product.resource(); int amount=product==null?legacy:product.quantity();
        if (sandbox) {
            // All free test delivery paths are finite, including the existing personal consumable path.
            // Serialize different transactions for the same tester; refunded grants still spend the budget.
            jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",Object.class,
                    "sandbox-delivery:"+user.getBillingCustomerId());
            long delivered=jdbc.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM credit_purchases WHERE customer_id=? AND environment='SANDBOX' AND resource=?",
                    Long.class,user.getBillingCustomerId(),resource);
            if (delivered+amount> sandboxPolicy.creditLimit(resource)) return;
        }
        lock(account);
        boolean alreadyRefunded=old!=null && Boolean.TRUE.equals(old.get("refunded"));
        if (old==null) {
            jdbc.update("INSERT INTO credit_purchases(transaction_id,customer_id,account_id,product_id,resource,quantity,environment) VALUES (?,?,?,?,?,?,?)",transactionId,user.ensureBillingCustomerId(),account,productId,resource,amount,environment);
        } else {
            environment=(String)old.get("environment");
            jdbc.update("UPDATE credit_purchases SET customer_id=?,account_id=?,resource=?,quantity=?,attribution_pending=FALSE WHERE transaction_id=? AND environment=?",
                    user.ensureBillingCustomerId(),account,resource,amount,transactionId,environment);
        }
        if (!alreadyRefunded)
            jdbc.update("UPDATE credit_wallets SET permanent=permanent+? WHERE account_id=? AND resource=?",amount,account,resource);
        event("purchase:"+environment+":"+transactionId,account,resource,amount,"PURCHASE");
        if (alreadyRefunded) event("refund:"+environment+":"+transactionId,account,resource,-amount,"REFUND");
    }

    private void applyPurchaseState(Map<String,Object> old,String eventType,java.time.Instant eventAt) {
        boolean refund="CANCELLATION".equals(eventType) || "API_REFUNDED".equals(eventType);
        boolean snapshot="API_RECONCILED".equals(eventType) || "API_REFUNDED".equals(eventType);
        var last=(Timestamp)old.get("state_event_at");
        if (last!=null) {
            // An unversioned manual snapshot cannot overwrite an explicitly ordered webhook.
            if (eventAt==null || eventAt.isBefore(last.toInstant())) return;
            if (eventAt.equals(last.toInstant()) && Set.of("REFUND_REVERSED","API_RECONCILED").contains(String.valueOf(old.get("state_event_type"))) && refund) return;
        }
        String transaction=(String)old.get("transaction_id"),environment=(String)old.get("environment");
        long revision=number(old,"state_revision");
        if (refund!=Boolean.TRUE.equals(old.get("refunded"))) {
            String account=(String)old.get("account_id");
            if (account!=null) {
                lock(account);
                String resource=(String)old.get("resource"); long amount=number(old,"quantity");
                if (refund) {
                    jdbc.update("UPDATE credit_wallets SET debt=debt+GREATEST(0,?-permanent),permanent=GREATEST(0,permanent-?) WHERE account_id=? AND resource=?",amount,amount,account,resource);
                } else {
                    jdbc.update("UPDATE credit_wallets SET permanent=permanent+GREATEST(0,?-debt),debt=GREATEST(0,debt-?) WHERE account_id=? AND resource=?",amount,amount,account,resource);
                }
                String key=refund && revision==0 ? "refund:"+environment+":"+transaction
                        : "purchase-state:"+SubscriptionPeriodCredits.digest(environment+":"+transaction)+":"+(revision+1);
                event(key,account,resource,refund?-amount:amount,refund?"REFUND":"REFUND_REVERSED");
            }
            revision++;
        }
        // API observation time is not a provider lifecycle event. A delayed real webhook must
        // still advance provider event order even when its timestamp precedes that observation.
        jdbc.update("UPDATE credit_purchases SET refunded=?,state_event_at=?,state_event_type=?,state_revision=?,state_snapshot_at=?,state_recorded_at=clock_timestamp() WHERE transaction_id=? AND environment=?",
                refund,snapshot?old.get("state_event_at"):eventAt==null?null:Timestamp.from(eventAt),eventType,revision,
                snapshot?Timestamp.from(eventAt):old.get("state_snapshot_at"),transaction,environment);
    }

    private void event(String key,String account,String resource,long amount,String reason) {
        jdbc.update("INSERT INTO credit_events(event_key,account_id,resource,amount,reason) VALUES (?,?,?,?,?) ON CONFLICT DO NOTHING",key,account,resource,amount,reason);
    }

    @Transactional(readOnly=true)
    public boolean purchaseConfirmed(User user,String transaction) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM credit_purchases WHERE transaction_id=? AND customer_id=? AND NOT refunded AND account_id=? AND (environment<>'SANDBOX' OR ?))",
                Boolean.class,transaction,user.ensureBillingCustomerId(),accountId(user),sandboxPolicy.allows(user)));
    }

    @Transactional
    public void grantWelcome(User user, String deviceHash, String identityHash) {
        String account=accountId(user); lock(account);
        int claimed=jdbc.update("INSERT INTO credit_welcome_claims(device_hash,identity_hash,account_id) VALUES (?,?,?) ON CONFLICT DO NOTHING",deviceHash,identityHash,account);
        if (claimed==0) return;
        for (String resource:List.of("ANALYSIS","ASSISTANT")) {
            int amount=resource.equals("ANALYSIS")?1:2;
            jdbc.update("UPDATE credit_wallets SET permanent=permanent+? WHERE account_id=? AND resource=?",amount,account,resource);
            event("welcome:"+account+":"+resource,account,resource,amount,"WELCOME");
        }
    }
}
