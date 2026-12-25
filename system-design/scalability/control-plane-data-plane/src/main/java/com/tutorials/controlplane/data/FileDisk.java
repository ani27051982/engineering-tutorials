package com.tutorials.controlplane.data;

import com.tutorials.controlplane.support.StepHook;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Optional;

/**
 * A disk in a folder. A file is written next to the old one, forced to the disk and then renamed.
 * Whenever the power goes, there is a complete copy: the old or the new one.
 *
 * @author Animesh Kumar Dubey
 */
public final class FileDisk implements Disk {

    private final Path dir;
    private final StepHook hook;

    /**
     * Creates the disk.
     *
     * @param dir  a folder that survives a restart of the server
     * @param hook called after each step of a save
     */
    public FileDisk(Path dir, StepHook hook) {
        this.dir = dir;
        this.hook = hook;
    }

    @Override
    public Optional<byte[]> load(String name, int maxSize) {
        try (InputStream in = Files.newInputStream(dir.resolve(name))) {
            return Optional.of(in.readNBytes(maxSize + 1));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    @Override
    public void save(String name, byte[] bytes) throws IOException {
        Files.createDirectories(dir);
        Path aside = dir.resolve(name + ".new");
        try (FileChannel out = FileChannel.open(aside, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            out.write(ByteBuffer.wrap(bytes, 0, bytes.length / 2));
            hook.after("half of the copy is written");
            out.write(ByteBuffer.wrap(bytes, bytes.length / 2, bytes.length - bytes.length / 2));
            // Without this, a power cut after the rename can leave a file of the right name and full of zeros.
            out.force(true);
        }
        hook.after("the copy is on the disk");
        Files.move(aside, dir.resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        // The rename itself is a change of the folder, and needs its own way to the disk.
        try (FileChannel folder = FileChannel.open(dir, StandardOpenOption.READ)) {
            folder.force(true);
        }
        hook.after("the copy is renamed");
    }
}
