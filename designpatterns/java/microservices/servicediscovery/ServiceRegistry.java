package microservices.servicediscovery;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * The registry of the Service Discovery pattern: instances register, send heartbeats and expire.
 *
 * <p>Instances come and go (deploys, autoscaling, crashes), so callers cannot hard-code addresses.
 * Every instance registers here and then sends a heartbeat every few seconds. An instance whose
 * last heartbeat is {@code ttlMillis} old <em>or older</em> is expired: it is no longer returned by
 * {@link #healthyInstances}, and {@link #evictExpired} removes it. A crashed instance never
 * deregisters, so the TTL is what removes it. Behaviour matches {@code servicediscovery.json}.
 *
 * <p>Thread safety: every method is {@code synchronized}; real instances register and heartbeat
 * concurrently. Time comes from an injected clock so tests never sleep.
 *
 * @author Animesh Kumar Dubey
 */
public final class ServiceRegistry {

    private final long ttlMillis;
    private final LongSupplier clock;
    // Key "service\u0000instanceId": a separator that cannot appear in a name keeps keys unique.
    private final Map<String, ServiceInstance> instances = new LinkedHashMap<>();

    /**
     * Creates an empty registry.
     *
     * @param ttlMillis how long an instance stays healthy after its last heartbeat, at least 1
     * @param clock current time in milliseconds
     * @throws IllegalArgumentException if {@code ttlMillis < 1} or the clock is null
     */
    public ServiceRegistry(long ttlMillis, LongSupplier clock) {
        if (ttlMillis < 1 || clock == null) {
            throw new IllegalArgumentException("ttlMillis >= 1 and a clock are required");
        }
        this.ttlMillis = ttlMillis;
        this.clock = clock;
    }

    private static String key(String service, String instanceId) {
        return service + '\u0000' + instanceId;
    }

    private boolean expired(ServiceInstance instance, long now) {
        // ">=": at exactly ttlMillis the instance is already gone. Every language picks this side.
        return now - instance.lastHeartbeatMillis() >= ttlMillis;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /**
     * Registers an instance, or re-registers it with a new address. Re-registering counts as a
     * heartbeat, which is how an expired instance comes back.
     *
     * @param service service name
     * @param instanceId instance id
     * @param address network address
     * @throws IllegalArgumentException if any argument is blank
     */
    public synchronized void register(String service, String instanceId, String address) {
        if (blank(service) || blank(instanceId) || blank(address)) {
            throw new IllegalArgumentException("service, instanceId and address must not be blank");
        }
        instances.put(key(service, instanceId), new ServiceInstance(service, instanceId, address, clock.getAsLong()));
    }

    /**
     * Refreshes an instance's lease.
     *
     * @param service service name
     * @param instanceId instance id
     * @throws UnknownInstanceException if the instance is not registered, or has already expired
     *     (it is then removed and must register again: quietly reviving it would hide that callers
     *     were already told it was gone)
     */
    public synchronized void heartbeat(String service, String instanceId) {
        String key = key(service, instanceId);
        ServiceInstance instance = instances.get(key);
        long now = clock.getAsLong();
        if (instance == null) {
            throw new UnknownInstanceException(service + "/" + instanceId + " is not registered");
        }
        if (expired(instance, now)) {
            instances.remove(key);
            throw new UnknownInstanceException(service + "/" + instanceId + " expired; register again");
        }
        instances.put(key, new ServiceInstance(service, instanceId, instance.address(), now));
    }

    /**
     * Removes an instance (graceful shutdown). Idempotent, so a shutdown hook may run twice.
     *
     * @param service service name
     * @param instanceId instance id
     * @return true if it was registered
     */
    public synchronized boolean deregister(String service, String instanceId) {
        return instances.remove(key(service, instanceId)) != null;
    }

    /**
     * Removes every expired instance.
     *
     * @return how many were removed
     */
    public synchronized int evictExpired() {
        long now = clock.getAsLong();
        int removed = 0;
        for (Iterator<ServiceInstance> it = instances.values().iterator(); it.hasNext(); ) {
            if (expired(it.next(), now)) {
                it.remove();
                removed++;
            }
        }
        return removed;
    }

    /**
     * The healthy instances of a service, sorted by instance id. Sorting makes round robin
     * deterministic and identical in every language.
     *
     * @param service service name
     * @return at least one instance
     * @throws UnknownServiceException if no instance of the service is registered
     * @throws NoHealthyInstanceException if all of its instances have expired
     */
    public synchronized List<ServiceInstance> healthyInstances(String service) {
        long now = clock.getAsLong();
        boolean known = false;
        List<ServiceInstance> healthy = new ArrayList<>();
        for (ServiceInstance instance : instances.values()) {
            if (instance.service().equals(service)) {
                known = true;
                if (!expired(instance, now)) {
                    healthy.add(instance);
                }
            }
        }
        if (!known) {
            throw new UnknownServiceException(service);
        }
        if (healthy.isEmpty()) {
            throw new NoHealthyInstanceException(service);
        }
        healthy.sort(Comparator.comparing(ServiceInstance::instanceId));
        return List.copyOf(healthy);
    }
}
