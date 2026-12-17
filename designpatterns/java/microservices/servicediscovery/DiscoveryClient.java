package microservices.servicediscovery;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Client-side load balancing over the registry: round robin across the healthy instances.
 *
 * <p>One counter per service, so traffic to {@code orders} does not shift which {@code users}
 * instance is picked next. The index is {@code counter % healthy.size()} against the
 * <em>current</em> healthy list, so it stays valid when instances expire or join.
 *
 * @author Animesh Kumar Dubey
 */
public final class DiscoveryClient {

    private final ServiceRegistry registry;
    private final Map<String, Long> counters = new HashMap<>();

    /**
     * Creates a client.
     *
     * @param registry where instances are looked up
     */
    public DiscoveryClient(ServiceRegistry registry) {
        this.registry = registry;
    }

    /**
     * Picks the next healthy instance. The counter moves only when an instance is returned.
     *
     * @param service service name
     * @return the chosen instance
     * @throws UnknownServiceException if no instance of the service is registered
     * @throws NoHealthyInstanceException if all of its instances have expired
     */
    public ServiceInstance nextInstance(String service) {
        List<ServiceInstance> healthy = registry.healthyInstances(service);
        long n;
        synchronized (this) {
            n = counters.getOrDefault(service, 0L);
            counters.put(service, n + 1);
        }
        return healthy.get((int) (n % healthy.size()));
    }
}
