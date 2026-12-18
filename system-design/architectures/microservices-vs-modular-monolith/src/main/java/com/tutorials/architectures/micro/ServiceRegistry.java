package com.tutorials.architectures.micro;

import com.tutorials.architectures.support.TimeSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Service discovery: instances register their address, send heartbeats, and callers ask for
 * the healthy instances of a service by name (the role Consul, Eureka or the Kubernetes
 * endpoints API play).
 *
 * <p>An instance is healthy while its last heartbeat is younger than the TTL. A process that
 * crashes does not deregister: callers keep getting its address until the TTL runs out, which
 * is why the RPC client must also fail over to another instance on a refused connection.
 *
 * @author Animesh Kumar Dubey
 */
public final class ServiceRegistry {

    /**
     * One registered instance.
     *
     * @param service       service name
     * @param id            instance id, for example {@code payments-2}
     * @param baseUrl       where it listens
     * @param lastHeartbeat time of its last heartbeat (microseconds)
     */
    public record Instance(String service, String id, String baseUrl, long lastHeartbeat) {
    }

    private final TimeSource clock;
    private final long ttlMicros;
    private final Map<String, Instance> instances = new LinkedHashMap<>();

    /**
     * Creates a registry.
     *
     * @param clock     time source
     * @param ttlMicros how long an instance stays healthy without a heartbeat
     */
    public ServiceRegistry(TimeSource clock, long ttlMicros) {
        this.clock = clock;
        this.ttlMicros = ttlMicros;
    }

    /**
     * Registers (or re-registers at a new address) an instance.
     *
     * @param service service name
     * @param id      instance id
     * @param baseUrl address
     */
    public synchronized void register(String service, String id, String baseUrl) {
        instances.put(id, new Instance(service, id, baseUrl, clock.micros()));
    }

    /**
     * Records a heartbeat.
     *
     * @param id instance id
     * @return false if the instance is not registered
     */
    public synchronized boolean heartbeat(String id) {
        Instance i = instances.get(id);
        if (i == null) {
            return false;
        }
        instances.put(id, new Instance(i.service(), id, i.baseUrl(), clock.micros()));
        return true;
    }

    /**
     * Removes an instance (a clean shutdown).
     *
     * @param id instance id
     */
    public synchronized void deregister(String id) {
        instances.remove(id);
    }

    /**
     * The instances of a service that sent a heartbeat within the TTL, in id order.
     *
     * @param service service name
     * @return the healthy instances
     */
    public synchronized List<Instance> healthy(String service) {
        long now = clock.micros();
        List<Instance> out = new ArrayList<>();
        for (Instance i : instances.values()) {
            if (i.service().equals(service) && now - i.lastHeartbeat() <= ttlMicros) {
                out.add(i);
            }
        }
        out.sort((a, b) -> a.id().compareTo(b.id()));
        return out;
    }

    /** @return every registered instance, healthy or not */
    public synchronized List<Instance> all() {
        return new ArrayList<>(instances.values());
    }
}
