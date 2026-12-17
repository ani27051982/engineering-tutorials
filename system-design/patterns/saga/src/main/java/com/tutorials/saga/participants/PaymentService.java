package com.tutorials.saga.participants;

import com.tutorials.saga.bus.Kind;
import com.tutorials.saga.bus.Message;
import com.tutorials.saga.bus.MessageBus;
import com.tutorials.saga.bus.OrderDetails;
import com.tutorials.saga.bus.Outcome;
import com.tutorials.saga.core.Hashing;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.Scheduler;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Charges cards: the saga's pivot transaction.
 *
 * <p>A charge is <b>not</b> naturally idempotent: every execution appends a charge. That
 * is deliberate (most payment calls are like this), so this participant shows what the
 * inbox prevents: with deduplication off, a duplicated command charges the card twice.
 *
 * <p>Whether a card is declined is decided per saga ({@code tok_decline}, or a
 * deterministic share {@code declineRate}), so a retry gets the same answer, as with a
 * real issuer.
 *
 * @author Animesh Kumar Dubey
 */
public final class PaymentService extends Participant {

    /**
     * One charge.
     *
     * @param id          charge id
     * @param sagaId      saga
     * @param amountMinor amount
     */
    public record Charge(String id, String sagaId, long amountMinor) {
    }

    private final Map<String, Integer> chargesBySaga = new HashMap<>();
    private long charges;
    private long chargedMinor;
    private long declines;

    /**
     * @param scheduler clock
     * @param bus       bus
     * @param config    faults and switches
     * @param rng       random source
     */
    public PaymentService(Scheduler scheduler, MessageBus bus, SagaConfig config, SplittableRandom rng) {
        super("payment", scheduler, bus, config, rng);
        listen(Kind.INVENTORY_RESERVED.name());
    }

    /**
     * Charges the order's card.
     *
     * @param sagaId saga
     * @param o      order
     * @return OK, or REJECTED when declined
     */
    public Result charge(String sagaId, OrderDetails o) {
        if ("tok_decline".equals(o.card()) || Hashing.unit(config.seed ^ 0xDEC1, sagaId) < config.declineRate) {
            declines++;
            return new Result(Outcome.REJECTED, "card declined");
        }
        charges++;
        chargedMinor += o.amountMinor();
        int n = chargesBySaga.merge(sagaId, 1, Integer::sum);
        return new Result(Outcome.OK, "charged ch_" + sagaId + (n > 1 ? "#" + n : ""));
    }

    @Override
    protected Message execute(Message cmd) {
        if (cmd.kind() != Kind.CHARGE_PAYMENT) {
            throw new IllegalArgumentException("payment cannot handle " + cmd.kind());
        }
        Result r = charge(cmd.sagaId(), cmd.order());
        return Message.reply(cmd, r.outcome(), r.reason());
    }

    @Override
    protected List<Outgoing> react(Message ev) {
        if (ev.kind() != Kind.INVENTORY_RESERVED) {
            return List.of();
        }
        Result r = charge(ev.sagaId(), ev.order());
        Kind next = r.outcome() == Outcome.OK ? Kind.PAYMENT_CHARGED : Kind.PAYMENT_DECLINED;
        return List.of(new Outgoing(next.name(),
                Message.event(next, ev.sagaId(), ev.partition(), ev.order(), r.reason())));
    }

    @Override
    protected double transientRate() {
        return config.paymentTransient;
    }

    @Override
    protected long medianServiceMicros() {
        return config.paymentService;
    }

    /**
     * @param sagaId saga
     * @return how many times its card was charged
     */
    public int chargesFor(String sagaId) {
        return chargesBySaga.getOrDefault(sagaId, 0);
    }

    /** @return charges made */
    public long charges() {
        return charges;
    }

    /** @return money charged, in cents */
    public long chargedMinor() {
        return chargedMinor;
    }

    /** @return declines */
    public long declines() {
        return declines;
    }
}
