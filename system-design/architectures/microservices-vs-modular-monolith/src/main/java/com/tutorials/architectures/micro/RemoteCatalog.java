package com.tutorials.architectures.micro;

import com.tutorials.architectures.modules.catalog.CatalogApi;
import com.tutorials.architectures.modules.catalog.Product;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link CatalogApi} over HTTP: the catalog service as seen by the cart service, the orders
 * service and the gateway.
 *
 * @author Animesh Kumar Dubey
 */
public final class RemoteCatalog implements CatalogApi {

    static final String SERVICE = "catalog";
    private final RpcClient rpc;

    /** @param rpc the caller's RPC client */
    public RemoteCatalog(RpcClient rpc) {
        this.rpc = rpc;
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<Product> products(int limit) {
        RpcClient.Reply r = Remote.ok(SERVICE, rpc.call(SERVICE, "GET", "/products?limit=" + limit, null, true));
        List<Product> out = new ArrayList<>();
        for (Object o : Wire.list(r.json(), "products")) {
            out.add(Wire.product((Map<String, Object>) o));
        }
        return out;
    }

    @Override
    public Optional<Product> product(String sku) {
        RpcClient.Reply r = rpc.call(SERVICE, "GET", "/products/" + Remote.enc(sku), null, true);
        if (r.status() == 404) {
            return Optional.empty();
        }
        return Optional.of(Wire.product(Remote.ok(SERVICE, r).json()));
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Long> prices(Collection<String> skus) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("skus", new ArrayList<Object>(skus));
        RpcClient.Reply r = Remote.ok(SERVICE, rpc.call(SERVICE, "POST", "/prices", body, true));
        Map<String, Long> out = new LinkedHashMap<>();
        ((Map<String, Object>) r.json().get("prices")).forEach((k, v) -> out.put(k, (Long) v));
        return out;
    }

    @Override
    public void upsert(Product p) {
        Map<String, Object> body = Wire.product(p);
        Remote.ok(SERVICE, rpc.call(SERVICE, "PUT", "/products/" + Remote.enc(p.sku()), body, true));
    }
}
