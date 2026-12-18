package com.tutorials.architectures.micro;

import com.tutorials.architectures.modules.inventory.InventoryApi;
import com.tutorials.architectures.modules.inventory.ReservationState;
import com.tutorials.architectures.modules.inventory.ReserveResult;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * {@link InventoryApi} over HTTP. Every mutating call carries the reservation id, so all of
 * them are retried safely.
 *
 * @author Animesh Kumar Dubey
 */
public final class RemoteInventory implements InventoryApi {

    static final String SERVICE = "inventory";
    private final RpcClient rpc;

    /** @param rpc the caller's RPC client */
    public RemoteInventory(RpcClient rpc) {
        this.rpc = rpc;
    }

    @Override
    public void setStock(String sku, int onHand) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("onHand", (long) onHand);
        Remote.ok(SERVICE, rpc.call(SERVICE, "PUT", "/stock/" + Remote.enc(sku), body, true));
    }

    @Override
    public int available(String sku) {
        return (int) Wire.num(Remote.ok(SERVICE, rpc.call(SERVICE, "GET", "/stock/" + Remote.enc(sku), null, true))
                .json(), "available");
    }

    @Override
    public ReserveResult reserve(String reservationId, Map<String, Integer> lines) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", reservationId);
        body.put("lines", Wire.quantities(lines));
        return ReserveResult.valueOf(Wire.str(Remote.ok(SERVICE,
                rpc.call(SERVICE, "POST", "/reservations", body, true)).json(), "result"));
    }

    @Override
    public boolean release(String reservationId) {
        return Boolean.TRUE.equals(Remote.ok(SERVICE, rpc.call(SERVICE, "POST",
                "/reservations/" + Remote.enc(reservationId) + "/release", null, true)).json().get("released"));
    }

    @Override
    public boolean commit(String reservationId) {
        return Boolean.TRUE.equals(Remote.ok(SERVICE, rpc.call(SERVICE, "POST",
                "/reservations/" + Remote.enc(reservationId) + "/commit", null, true)).json().get("committed"));
    }

    @Override
    public Optional<ReservationState> reservation(String reservationId) {
        RpcClient.Reply r = rpc.call(SERVICE, "GET", "/reservations/" + Remote.enc(reservationId), null, true);
        if (r.status() == 404) {
            return Optional.empty();
        }
        return Optional.of(ReservationState.valueOf(Wire.str(Remote.ok(SERVICE, r).json(), "state")));
    }
}
