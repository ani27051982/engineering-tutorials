package com.tutorials.parking.payment;

import com.tutorials.parking.core.Rand;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * An in-memory payment provider with injectable faults, and a ledger that counts double
 * charges: two successful charges for the same intent (the same ticket's same payment).
 *
 * <p>Faults, drawn per call from a seeded random source:
 * <ul>
 *   <li>{@code timeoutAfterCharge}: the charge happens but the answer is lost. The dangerous
 *       one: a retry with a new key charges again.</li>
 *   <li>{@code timeoutBeforeCharge}: nothing happens, the caller still waits for the timeout.</li>
 *   <li>{@code decline}: the card is declined.</li>
 *   <li>{@code down}: every call is refused at once.</li>
 * </ul>
 * Latency is spent through a {@link Sleeper}, so the simulation sees it as virtual time.
 *
 * @author Animesh Kumar Dubey
 */
public final class FakeProvider implements PaymentProvider {

    /** Fault settings; mutable so the API and the examples can change them at run time. */
    public static final class Faults {
        /** Share of calls that charge and then time out. */
        public volatile double timeoutAfterCharge;
        /** Share of calls that time out without charging. */
        public volatile double timeoutBeforeCharge;
        /** Share of calls declined. */
        public volatile double decline;
        /** Refuse everything. */
        public volatile boolean down;

        /** @return a copy as a map, for the API */
        public Map<String, Object> view() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("timeoutAfterCharge", timeoutAfterCharge);
            m.put("timeoutBeforeCharge", timeoutBeforeCharge);
            m.put("decline", decline);
            m.put("down", down);
            return m;
        }

        /** Clears every fault. */
        public void clear() {
            timeoutAfterCharge = 0;
            timeoutBeforeCharge = 0;
            decline = 0;
            down = false;
        }
    }

    private final Faults faults = new Faults();
    private final Rand rand;
    private final Sleeper sleeper;
    private final double medianMicros;
    private final long timeoutMicros;
    private final ConcurrentHashMap<String, ProviderResult> byKey = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<String>> chargesByIntent = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong();
    private final AtomicLong calls = new AtomicLong();
    private final AtomicLong charges = new AtomicLong();
    private final AtomicLong chargedMinor = new AtomicLong();
    private final AtomicLong replays = new AtomicLong();

    /**
     * @param rand          fault and latency draws
     * @param sleeper       where latency goes
     * @param medianMicros  median latency of a call (0 for none)
     * @param timeoutMicros what a timed-out call costs the caller
     */
    public FakeProvider(Rand rand, Sleeper sleeper, double medianMicros, long timeoutMicros) {
        this.rand = rand;
        this.sleeper = sleeper;
        this.medianMicros = medianMicros;
        this.timeoutMicros = timeoutMicros;
    }

    /** @return the fault settings */
    public Faults faults() {
        return faults;
    }

    @Override
    public ProviderResult charge(String providerKey, String intent, long amountMinor)
            throws ProviderTimeoutException, ProviderUnavailableException {
        calls.incrementAndGet();
        if (faults.down) {
            sleeper.sleep(2_000);
            throw new ProviderUnavailableException();
        }
        double draw = rand.next();
        double latency = medianMicros > 0 ? rand.lognormal(medianMicros, 0.4) : 0;
        double tBefore = faults.timeoutBeforeCharge;
        double tAfter = faults.timeoutAfterCharge;
        double dec = faults.decline;
        if (draw < tBefore) {
            // lost on the way in: the provider never saw this call, not even its key
            sleeper.sleep(timeoutMicros);
            throw new ProviderTimeoutException();
        }
        ProviderResult known = byKey.get(providerKey);
        if (known != null) {
            sleeper.sleep((long) latency);
            replays.incrementAndGet();
            return new ProviderResult(known.chargeId(), known.amountMinor(), known.declined(), true);
        }
        ProviderResult r;
        if (draw < tBefore + dec) {
            r = new ProviderResult("ch_" + ids.incrementAndGet(), 0, true, false);
            r = remember(providerKey, intent, r);
        } else {
            r = remember(providerKey, intent, new ProviderResult("ch_" + ids.incrementAndGet(), amountMinor, false, false));
        }
        if (draw >= tBefore + dec && draw < tBefore + dec + tAfter) {
            sleeper.sleep(timeoutMicros);
            throw new ProviderTimeoutException();
        }
        sleeper.sleep((long) latency);
        return r;
    }

    private ProviderResult remember(String key, String intent, ProviderResult r) {
        ProviderResult prev = byKey.putIfAbsent(key, r);
        if (prev != null) {
            replays.incrementAndGet();
            return new ProviderResult(prev.chargeId(), prev.amountMinor(), prev.declined(), true);
        }
        if (!r.declined()) {
            charges.incrementAndGet();
            chargedMinor.addAndGet(r.amountMinor());
            chargesByIntent.computeIfAbsent(intent, i -> java.util.Collections.synchronizedList(new ArrayList<>()))
                    .add(r.chargeId());
        }
        return r;
    }

    /** @return intents charged more than once (each is a customer charged twice) */
    public long doubleCharges() {
        long n = 0;
        for (List<String> l : chargesByIntent.values()) {
            if (l.size() > 1) {
                n += l.size() - 1;
            }
        }
        return n;
    }

    /**
     * @param intent intent
     * @return successful charges recorded for it
     */
    public int chargesFor(String intent) {
        List<String> l = chargesByIntent.get(intent);
        return l == null ? 0 : l.size();
    }

    /** @return calls received */
    public long calls() {
        return calls.get();
    }

    /** @return successful charges */
    public long charges() {
        return charges.get();
    }

    /** @return total amount charged */
    public long chargedMinor() {
        return chargedMinor.get();
    }

    /** @return calls answered from the key store */
    public long replays() {
        return replays.get();
    }
}
