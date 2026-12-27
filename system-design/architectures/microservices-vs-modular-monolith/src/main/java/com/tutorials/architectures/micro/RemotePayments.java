package com.tutorials.architectures.micro;

import com.tutorials.architectures.modules.payments.Payment;
import com.tutorials.architectures.modules.payments.PaymentResult;
import com.tutorials.architectures.modules.payments.PaymentStatus;
import com.tutorials.architectures.modules.payments.PaymentsApi;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link PaymentsApi} over HTTP. The payment id is the idempotency key end to end (orders to
 * payments to the provider), so a retried charge never charges twice.
 *
 * @author Animesh Kumar Dubey
 */
public final class RemotePayments implements PaymentsApi {

    static final String SERVICE = "payments";
    private final RpcClient rpc;

    /** @param rpc the caller's RPC client */
    public RemotePayments(RpcClient rpc) {
        this.rpc = rpc;
    }

    @Override
    public PaymentResult charge(String paymentId, String userId, long amountCents) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", paymentId);
        body.put("userId", userId);
        body.put("amountCents", amountCents);
        Map<String, Object> r = Remote.ok(SERVICE, rpc.call(SERVICE, "POST", "/charges", body, true)).json();
        return new PaymentResult(paymentId, PaymentStatus.valueOf(Wire.str(r, "status")),
                Boolean.TRUE.equals(r.get("duplicate")));
    }

    @Override
    public PaymentStatus refundIfCharged(String paymentId) {
        return PaymentStatus.valueOf(Wire.str(Remote.ok(SERVICE, rpc.call(SERVICE, "POST",
                "/charges/" + Remote.enc(paymentId) + "/refund", null, true)).json(), "status"));
    }

    @Override
    public Optional<Payment> payment(String paymentId) {
        RpcClient.Reply r = rpc.call(SERVICE, "GET", "/charges/" + Remote.enc(paymentId), null, true);
        if (r.status() == 404) {
            return Optional.empty();
        }
        return Optional.of(Wire.payment(Remote.ok(SERVICE, r).json()));
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<Payment> unsettled() {
        List<Payment> out = new ArrayList<>();
        for (Object o : Wire.list(Remote.ok(SERVICE, rpc.call(SERVICE, "GET", "/charges", null, true)).json(),
                "unsettled")) {
            out.add(Wire.payment((Map<String, Object>) o));
        }
        return out;
    }
}
