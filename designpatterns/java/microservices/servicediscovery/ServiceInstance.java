package microservices.servicediscovery;

/**
 * One running copy of a service, as the registry knows it.
 *
 * @param service service name, for example {@code orders}
 * @param instanceId unique id of this copy within the service
 * @param address where to reach it, for example {@code 10.0.0.1:8080}
 * @param lastHeartbeatMillis clock time of the registration or the last heartbeat
 *
 * @author Animesh Kumar Dubey
 */
public record ServiceInstance(String service, String instanceId, String address, long lastHeartbeatMillis) {
}
