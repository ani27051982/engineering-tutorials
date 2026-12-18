package com.tutorials.architectures.sim;

import com.tutorials.architectures.shared.DependencyException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

/**
 * The "network" between in-process modules, for the simulation and the unit tests: each
 * module API is wrapped in a proxy that either calls the real module or throws the
 * {@link DependencyException} a failed RPC would have produced. The simulation decides,
 * from simulated time, whether a call timed out or was refused, then sets the link before
 * running the real step.
 *
 * @author Animesh Kumar Dubey
 */
public final class Links {

    private final Map<String, DependencyException.Kind> failing = new HashMap<>();
    private final Map<String, Long> calls = new HashMap<>();

    /**
     * Wraps a module API.
     *
     * @param service the service name the calls go to
     * @param type    the API interface
     * @param target  the real module
     * @param <T>     the API type
     * @return the proxy
     */
    public <T> T wrap(String service, Class<T> type, T target) {
        Object proxy = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (p, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return method.invoke(target, args);
            }
            calls.merge(service, 1L, Long::sum);
            DependencyException.Kind kind = failing.get(service);
            if (kind != null) {
                throw new DependencyException(service, kind, "injected " + kind.name().toLowerCase(java.util.Locale.ROOT));
            }
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
        return type.cast(proxy);
    }

    /**
     * Makes every call to a service fail until {@link #heal}.
     *
     * @param service the service
     * @param kind    how
     */
    public void fail(String service, DependencyException.Kind kind) {
        failing.put(service, kind);
    }

    /**
     * Calls to a service succeed again.
     *
     * @param service the service
     */
    public void heal(String service) {
        failing.remove(service);
    }

    /**
     * Sets or clears a failure in one call.
     *
     * @param service the service
     * @param kind    how it fails, or null to heal
     */
    public void set(String service, DependencyException.Kind kind) {
        if (kind == null) {
            heal(service);
        } else {
            fail(service, kind);
        }
    }

    /** Heals every link. */
    public void healAll() {
        failing.clear();
    }

    /**
     * Calls made to a service (failed ones included).
     *
     * @param service the service
     * @return the count
     */
    public long calls(String service) {
        return calls.getOrDefault(service, 0L);
    }
}
