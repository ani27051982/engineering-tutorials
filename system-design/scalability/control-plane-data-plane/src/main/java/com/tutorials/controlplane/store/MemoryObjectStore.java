package com.tutorials.controlplane.store;

import com.tutorials.controlplane.support.StepHook;
import com.tutorials.controlplane.support.VirtualClock;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.UnaryOperator;

/**
 * An object store for examples and tests, with switches for what can go wrong. It can take time on
 * a {@link VirtualClock}, be down, hand out damaged bytes, and lose its writer in the middle of a put.
 *
 * @author Animesh Kumar Dubey
 */
public final class MemoryObjectStore implements ObjectStore {

    private final TreeMap<String, byte[]> objects = new TreeMap<>();
    private final VirtualClock clock;
    private final long callMs;
    private final long timeoutMs;
    private StepHook hook = StepHook.none();
    private UnaryOperator<byte[]> damage = UnaryOperator.identity();
    private boolean down;
    private long calls;
    private long bytesRead;

    /** Creates a store that answers at once. */
    public MemoryObjectStore() {
        this(new VirtualClock(0), 0, 0);
    }

    /**
     * Creates a store that takes time.
     *
     * @param clock     moved on by every call
     * @param callMs    how long a call takes
     * @param timeoutMs how long a caller waits when the store is down
     */
    public MemoryObjectStore(VirtualClock clock, long callMs, long timeoutMs) {
        this.clock = clock;
        this.callMs = callMs;
        this.timeoutMs = timeoutMs;
    }

    /**
     * Switches the store off and on.
     *
     * @param nowDown true for off
     */
    public synchronized void setDown(boolean nowDown) {
        this.down = nowDown;
    }

    /**
     * Changes what readers get, not what is stored.
     *
     * @param change applied to every object that is read
     */
    public synchronized void damageReads(UnaryOperator<byte[]> change) {
        this.damage = change;
    }

    /**
     * Sets who is told when half of an object is there. See {@link #put}.
     *
     * @param newHook the hook
     */
    public synchronized void setHook(StepHook newHook) {
        this.hook = newHook;
    }

    /** @return calls so far, the ones that failed included */
    public synchronized long calls() {
        return calls;
    }

    /** @return bytes that readers have received */
    public synchronized long bytesRead() {
        return bytesRead;
    }

    private void call() throws StoreException {
        calls++;
        clock.advance(down ? timeoutMs : callMs);
        if (down) {
            throw new StoreException("the object store does not answer");
        }
    }

    @Override
    public synchronized Optional<StoredObject> get(String name) throws StoreException {
        call();
        byte[] bytes = objects.get(name);
        if (bytes == null) {
            return Optional.empty();
        }
        byte[] seen = damage.apply(bytes.clone());
        bytesRead += seen.length;
        return Optional.of(new StoredObject(seen, StoredObject.of(bytes).tag()));
    }

    @Override
    public synchronized void put(String name, byte[] bytes) throws StoreException {
        call();
        objects.put(name, Arrays.copyOf(bytes, bytes.length / 2));
        hook.after("half of the object is there");
        objects.put(name, bytes.clone());
    }

    @Override
    public synchronized boolean putIf(String name, byte[] bytes, String tag) throws StoreException {
        call();
        byte[] old = objects.get(name);
        if (!Objects.equals(tag, old == null ? null : StoredObject.of(old).tag())) {
            return false;
        }
        objects.put(name, bytes.clone());
        return true;
    }

    @Override
    public synchronized List<String> list(String prefix) throws StoreException {
        call();
        return objects.keySet().stream().filter(name -> name.startsWith(prefix)).toList();
    }

    @Override
    public synchronized void delete(String name) throws StoreException {
        call();
        objects.remove(name);
    }
}
