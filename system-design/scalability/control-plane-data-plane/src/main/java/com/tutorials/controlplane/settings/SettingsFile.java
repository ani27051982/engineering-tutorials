package com.tutorials.controlplane.settings;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Function;

/**
 * One settings file, read or about to be written. {@link Envelope} shows the bytes around the
 * slots. A slot looks like this:
 *
 * <pre>
 * backend   name 32, three addresses of 32
 * route     prefix 64, backend 32, switch 32
 * customer  name 32, plan 16, key hash 32, its end 4, old key hash 32, its end 4, requests per second 4, zero 4
 * switch    name 32, on 1, zero 31
 * </pre>
 *
 * The end of a key is in seconds since 1970. The bytes of a slot that is not used are all zero.
 *
 * @param group         the servers it is for
 * @param version       number of these settings; a rollback gets a new one
 * @param writtenAt     when the publisher wrote it. Only for "how old is this?", never for a decision
 * @param bigDeletionAt the last version in which an operator confirmed a big deletion, 0 for none
 * @param settings      the content
 * @param bytes         the file as it is stored and sent. Do not change the array
 * @author Animesh Kumar Dubey
 */
public record SettingsFile(Group group, long version, long writtenAt, long bigDeletionAt, Settings settings,
                           byte[] bytes) {

    static final String WHAT = "SETTINGS";

    /**
     * Writes a file.
     *
     * @param layout        how many slots it has
     * @param group         the servers it is for
     * @param version       number of the settings
     * @param writtenAt     the time now
     * @param bigDeletionAt the last confirmed big deletion
     * @param settings      the content
     * @param key           signs it
     * @return the file; always {@code layout.fileSize()} bytes long
     * @throws IllegalArgumentException if something does not fit into its slots
     */
    public static SettingsFile write(Layout layout, Group group, long version, long writtenAt, long bigDeletionAt,
                                     Settings settings, SigningKey key) {
        ByteBuffer file = Envelope.begin(WHAT, layout.fileSize(), version, writtenAt, bigDeletionAt, group.label(), key,
                settings.backends().size(), settings.routes().size(), settings.customers().size(),
                settings.switches().size());
        putSlots(file, layout, settings);
        return new SettingsFile(group, version, writtenAt, bigDeletionAt, settings, Envelope.seal(file, key));
    }

    private static void putSlots(ByteBuffer file, Layout layout, Settings s) {
        putAll(file, s.backends(), layout.backends(), Layout.BACKEND, "backends", b -> {
            Envelope.putText(file, b.name(), 32);
            for (int i = 0; i < 3; i++) {
                Envelope.putText(file, i < b.addresses().size() ? b.addresses().get(i) : "", 32);
            }
        });
        putAll(file, s.routes(), layout.routes(), Layout.ROUTE, "routes", r -> {
            Envelope.putText(file, r.prefix(), 64);
            Envelope.putText(file, r.backend(), 32);
            Envelope.putText(file, r.onlyIf(), 32);
        });
        putAll(file, s.customers(), layout.customers(), Layout.CUSTOMER, "customers", c -> {
            Envelope.putText(file, c.name(), 32);
            Envelope.putText(file, c.plan(), 16);
            putKey(file, c.key());
            putKey(file, c.oldKey());
            file.putInt(c.perSecond());
        });
        putAll(file, s.switches(), layout.switches(), Layout.SWITCH, "switches", w -> {
            Envelope.putText(file, w.name(), 32);
            file.put((byte) (w.on() ? 1 : 0));
        });
    }

    private interface Put<T> {
        void into(T item);
    }

    private static <T> void putAll(ByteBuffer file, List<T> items, int slots, int size, String what, Put<T> put) {
        if (items.size() > slots) {
            throw new IllegalArgumentException(items.size() + " " + what + ", the file has room for " + slots);
        }
        int start = file.position();
        for (int i = 0; i < items.size(); i++) {
            put.into(items.get(i));
            file.position(start + (i + 1) * size);
        }
        file.position(start + slots * size);
    }

    /** A hash and the end of the key in seconds; 36 bytes. */
    private static void putKey(ByteBuffer file, ApiKey key) {
        if (key == null) {
            file.position(file.position() + 36);
        } else {
            file.put(HexFormat.of().parseHex(key.hash())).putInt((int) (key.expiresAt() / 1000));
        }
    }

    private static ApiKey key(ByteBuffer file) {
        byte[] hash = new byte[32];
        file.get(hash);
        long expiresAt = Integer.toUnsignedLong(file.getInt()) * 1000;
        for (byte b : hash) {
            if (b != 0) {
                return new ApiKey(HexFormat.of().formatHex(hash), expiresAt);
            }
        }
        return null;
    }

    /** Reads any bytes of the right length without an exception. Whether they make sense is for the checks. */
    static SettingsFile read(byte[] bytes, Layout layout) {
        Envelope.Header h = Envelope.header(bytes);
        ByteBuffer file = ByteBuffer.wrap(bytes).position(Envelope.HEADER);
        int[] used = h.used();
        List<Backend> backends = all(file, used[0], layout.backends(), Layout.BACKEND, f -> {
            String name = Envelope.text(f, 32);
            List<String> addresses = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                String address = Envelope.text(f, 32);
                if (!address.isEmpty()) {
                    addresses.add(address);
                }
            }
            return new Backend(name, addresses);
        });
        List<Route> routes = all(file, used[1], layout.routes(), Layout.ROUTE,
                f -> new Route(Envelope.text(f, 64), Envelope.text(f, 32), Envelope.text(f, 32)));
        List<Customer> customers = all(file, used[2], layout.customers(), Layout.CUSTOMER, f -> {
            String name = Envelope.text(f, 32);
            String plan = Envelope.text(f, 16);
            ApiKey key = key(f);
            ApiKey old = key(f);
            return new Customer(name, plan, f.getInt(), key, old);
        });
        List<FeatureSwitch> switches = all(file, used[3], layout.switches(), Layout.SWITCH,
                f -> new FeatureSwitch(Envelope.text(f, 32), f.get() == 1));
        Group group = h.group().equals(Group.FIRST.label()) ? Group.FIRST : Group.REST;
        return new SettingsFile(group, h.version(), h.writtenAt(), h.bigDeletionAt(),
                new Settings(backends, routes, customers, switches), bytes);
    }

    private static <T> List<T> all(ByteBuffer file, int used, int slots, int size, Function<ByteBuffer, T> read) {
        int start = file.position();
        List<T> out = new ArrayList<>();
        for (int i = 0; i < Math.min(used, slots); i++) {
            out.add(read.apply(file.position(start + i * size)));
        }
        file.position(start + slots * size);
        return out;
    }

    /**
     * Whether writing the settings again gives the same slots. If not, the file holds something that the reader did
     * not understand: wrong order, a count that is too high, or bytes where there should be zeros.
     */
    boolean readsBack(Layout layout) {
        ByteBuffer again = ByteBuffer.allocate(layout.fileSize()).position(Envelope.HEADER);
        int[] used = Envelope.header(bytes).used();
        if (used[0] != settings.backends().size() || used[1] != settings.routes().size()
                || used[2] != settings.customers().size() || used[3] != settings.switches().size()) {
            return false;
        }
        putSlots(again, layout, settings);
        int end = bytes.length - Envelope.TRAILER;
        return Arrays.equals(again.array(), Envelope.HEADER, end, bytes, Envelope.HEADER, end);
    }
}
