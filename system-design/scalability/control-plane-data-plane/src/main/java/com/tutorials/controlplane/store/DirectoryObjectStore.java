package com.tutorials.controlplane.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * An object store in a folder, used by {@link ObjectStoreServer}. One process owns the folder, so
 * a lock in memory is enough for {@link #putIf}.
 *
 * @author Animesh Kumar Dubey
 */
public final class DirectoryObjectStore implements ObjectStore {

    /** Work on the folder. */
    private interface Work<T> {
        T run() throws IOException;
    }

    private final Path dir;

    /**
     * Opens or creates the folder.
     *
     * @param dir the folder
     * @throws IOException if it cannot be created
     */
    public DirectoryObjectStore(Path dir) throws IOException {
        this.dir = Files.createDirectories(dir);
    }

    private synchronized <T> T locked(Work<T> work) throws StoreException {
        try {
            return work.run();
        } catch (IOException e) {
            throw new StoreException("the folder of the object store: " + e);
        }
    }

    /** Names become file names, so they must not lead out of the folder. */
    private Path file(String name) throws StoreException {
        if (!name.matches("[a-z0-9][a-z0-9-]{0,80}")) {
            throw new StoreException("not a valid object name");
        }
        return dir.resolve(name);
    }

    @Override
    public Optional<StoredObject> get(String name) throws StoreException {
        Path file = file(name);
        return locked(() -> Files.exists(file) ? Optional.of(StoredObject.of(Files.readAllBytes(file)))
                : Optional.empty());
    }

    @Override
    public void put(String name, byte[] bytes) throws StoreException {
        Path file = file(name);
        locked(() -> Files.write(file, bytes));
    }

    @Override
    public boolean putIf(String name, byte[] bytes, String tag) throws StoreException {
        Path file = file(name);
        return locked(() -> {
            String now = Files.exists(file) ? StoredObject.of(Files.readAllBytes(file)).tag() : null;
            if (!Objects.equals(tag, now)) {
                return false;
            }
            Path aside = Files.write(dir.resolve(name + ".new"), bytes);
            Files.move(aside, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return true;
        });
    }

    @Override
    public List<String> list(String prefix) throws StoreException {
        return locked(() -> {
            try (Stream<Path> files = Files.list(dir)) {
                return files.map(f -> f.getFileName().toString())
                        .filter(n -> n.startsWith(prefix) && !n.endsWith(".new")).sorted().toList();
            }
        });
    }

    @Override
    public void delete(String name) throws StoreException {
        Path file = file(name);
        locked(() -> Files.deleteIfExists(file));
    }
}
