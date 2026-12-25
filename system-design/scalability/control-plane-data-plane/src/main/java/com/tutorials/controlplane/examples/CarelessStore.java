package com.tutorials.controlplane.examples;

import com.tutorials.controlplane.store.ObjectStore;
import com.tutorials.controlplane.store.StoreException;
import com.tutorials.controlplane.store.StoredObject;
import java.util.List;
import java.util.Optional;

/**
 * A store whose compare-and-set does not compare. It shows what a publisher does that relies on its
 * lease alone.
 *
 * @param store does everything else
 * @author Animesh Kumar Dubey
 */
public record CarelessStore(ObjectStore store) implements ObjectStore {
    @Override
    public Optional<StoredObject> get(String name) throws StoreException {
        return store.get(name);
    }

    @Override
    public void put(String name, byte[] bytes) throws StoreException {
        store.put(name, bytes);
    }

    @Override
    public boolean putIf(String name, byte[] bytes, String tag) throws StoreException {
        store.put(name, bytes);
        return true;
    }

    @Override
    public List<String> list(String prefix) throws StoreException {
        return store.list(prefix);
    }

    @Override
    public void delete(String name) throws StoreException {
        store.delete(name);
    }
}
