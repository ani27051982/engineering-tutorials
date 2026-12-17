package structural.flyweight;

/**
 * Bytes used by a forest in the lesson's cost model, with and without sharing.
 *
 * @param withFlyweight trees x (coordinates + reference) + each type's data once
 * @param withoutFlyweight trees x (coordinates + their own copy of the type's data)
 *
 * @author Animesh Kumar Dubey
 */
public record MemoryEstimate(long withFlyweight, long withoutFlyweight) {

    /**
     * Bytes saved by sharing. Negative while few trees share a type: every tree pays for a
     * reference, and that only pays off through sharing.
     *
     * @return {@code withoutFlyweight - withFlyweight}
     */
    public long saved() {
        return withoutFlyweight - withFlyweight;
    }
}
