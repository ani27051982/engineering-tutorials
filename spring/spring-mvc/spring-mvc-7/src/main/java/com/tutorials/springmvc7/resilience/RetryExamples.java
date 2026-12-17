package com.tutorials.springmvc7.resilience;

import java.time.Duration;
import java.util.function.Supplier;

import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;

/**
 * Programmatic retries with {@link RetryTemplate} (spring-core, Spring 7.0), for code that is not
 * a Spring bean or needs a different policy per call.
 *
 * <p>{@code @Retryable} is the declarative front end of the very same machinery; use the template
 * when you cannot (or do not want to) go through a proxy.
 *
 * @author Animesh Kumar Dubey
 */
public final class RetryExamples {

    private RetryExamples() {
    }

    /**
     * Policy used below: retry only {@link WarehouseUnavailableException}, 3 retries, 10 ms
     * growing by a factor of 2 (10, 20, 40 ms).
     *
     * @return the policy
     */
    public static RetryPolicy warehousePolicy() {
        return RetryPolicy.builder()
                .includes(WarehouseUnavailableException.class)
                .maxRetries(3)
                .delay(Duration.ofMillis(10))
                .multiplier(2.0)
                .build();
    }

    /**
     * Runs {@code call} with {@link #warehousePolicy()}.
     *
     * <p>{@link RetryTemplate#invoke(Supplier)} rethrows the LAST failure itself when every attempt
     * failed; {@link RetryTemplate#execute} would instead throw a {@link RetryException} that
     * carries all the failures and the retry count.
     *
     * @param call the operation
     * @param <T>  result type
     * @return the first successful result
     */
    public static <T> T withWarehouseRetries(Supplier<T> call) {
        return new RetryTemplate(warehousePolicy()).invoke(call);
    }

    /**
     * Same as {@link #withWarehouseRetries} but reports how many retries were needed.
     *
     * @param call the operation
     * @return "ok after N retries" or "gave up after N retries"
     */
    public static String describe(Supplier<?> call) {
        // Count the retries with a listener-free approach: wrap the call and count invocations.
        int[] attempts = {0};
        try {
            new RetryTemplate(warehousePolicy()).execute(() -> {
                attempts[0]++;
                return call.get();
            });
            return "ok after " + (attempts[0] - 1) + " retries";
        } catch (RetryException e) {
            // getRetryCount(): how many retries ran (attempts minus the first one).
            return "gave up after " + e.getRetryCount() + " retries: " + e.getLastException().getMessage();
        }
    }
}
