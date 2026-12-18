package com.tutorials.architectures.psp;

import com.tutorials.architectures.modules.payments.PaymentProvider;
import com.tutorials.architectures.modules.payments.ProviderCharge;
import com.tutorials.architectures.shared.DependencyException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A stand-in for an external payment provider (Stripe, Adyen, ...), with the properties
 * that matter here: charges are idempotent by key, a timeout leaves the caller not knowing
 * whether the charge happened, and the operator can make it slow, down or declining.
 *
 * <ul>
 *   <li>A user id starting with {@code declined} is always declined (a card that fails).</li>
 *   <li>{@link #setLatencyMs}: every call really waits this long; if that is more than the
 *       client timeout ({@link #setTimeoutMs}), the charge IS applied but the caller gets a
 *       {@code TIMEOUT}, which is the ambiguous case a saga must handle.</li>
 *   <li>{@link #setDown}: every call fails with {@code UNAVAILABLE}, nothing is charged.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class FakePaymentProvider implements PaymentProvider {

    /** One charge at the provider. */
    private record Charge(String userId, long amountCents, boolean approved, boolean refunded, String reference) {
    }

    private final Map<String, Charge> charges = new LinkedHashMap<>();
    private final Map<String, Boolean> voided = new LinkedHashMap<>();
    private final AtomicInteger chargeCalls = new AtomicInteger();
    private final AtomicInteger refundCalls = new AtomicInteger();
    private volatile long latencyMs;
    private volatile long timeoutMs = 1_000;
    private volatile boolean down;
    private int references;

    @Override
    public ProviderCharge charge(String key, String userId, long amountCents) {
        chargeCalls.incrementAndGet();
        if (down) {
            throw new DependencyException("psp", DependencyException.Kind.UNAVAILABLE, "provider is down");
        }
        ProviderCharge answer;
        synchronized (this) {
            Charge c = charges.get(key);
            if (c == null && voided.containsKey(key)) {
                answer = new ProviderCharge(false, null, "voided");
            } else {
                if (c == null) {
                    boolean ok = !userId.startsWith("declined");
                    c = new Charge(userId, amountCents, ok, false, ok ? String.format("ch_%05d", ++references) : null);
                    charges.put(key, c);
                }
                answer = new ProviderCharge(c.approved(), c.reference(), c.approved() ? null : "card declined");
            }
        }
        waitFor(Math.min(latencyMs, timeoutMs));
        if (latencyMs > timeoutMs) {
            throw new DependencyException("psp", DependencyException.Kind.TIMEOUT,
                    "no answer within " + timeoutMs + " ms (the charge may have happened)");
        }
        return answer;
    }

    @Override
    public boolean refund(String key) {
        refundCalls.incrementAndGet();
        if (down) {
            throw new DependencyException("psp", DependencyException.Kind.UNAVAILABLE, "provider is down");
        }
        synchronized (this) {
            Charge c = charges.get(key);
            if (c == null) {
                voided.put(key, true);
                return false;
            }
            if (c.approved() && !c.refunded()) {
                charges.put(key, new Charge(c.userId(), c.amountCents(), true, true, c.reference()));
                return true;
            }
            return false;
        }
    }

    private static void waitFor(long ms) {
        if (ms <= 0) {
            return;
        }
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** @param ms how long each call takes */
    public void setLatencyMs(long ms) {
        this.latencyMs = Math.max(0, ms);
    }

    /** @param ms the client's timeout */
    public void setTimeoutMs(long ms) {
        this.timeoutMs = Math.max(1, ms);
    }

    /** @param down true to refuse every call */
    public void setDown(boolean down) {
        this.down = down;
    }

    /** @return charge calls received (repeats included) */
    public int chargeCalls() {
        return chargeCalls.get();
    }

    /** @return refund calls received */
    public int refundCalls() {
        return refundCalls.get();
    }

    /** @return distinct charges approved and not refunded (money actually kept) */
    public synchronized int moneyKept() {
        int n = 0;
        for (Charge c : charges.values()) {
            if (c.approved() && !c.refunded()) {
                n++;
            }
        }
        return n;
    }

    /** @return distinct approved charges, refunded or not */
    public synchronized int approvedCharges() {
        int n = 0;
        for (Charge c : charges.values()) {
            if (c.approved()) {
                n++;
            }
        }
        return n;
    }

    /** @return refunded charges */
    public synchronized int refunded() {
        int n = 0;
        for (Charge c : charges.values()) {
            if (c.refunded()) {
                n++;
            }
        }
        return n;
    }

    /** @return a summary for stats endpoints */
    public synchronized Map<String, Object> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("chargeCalls", chargeCalls.get());
        m.put("approvedCharges", approvedCharges());
        m.put("refunded", refunded());
        m.put("moneyKept", moneyKept());
        m.put("latencyMs", latencyMs);
        m.put("down", down);
        return m;
    }
}
