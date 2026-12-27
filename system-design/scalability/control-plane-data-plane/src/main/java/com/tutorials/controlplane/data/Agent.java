package com.tutorials.controlplane.data;

import com.tutorials.controlplane.control.Pointer;
import com.tutorials.controlplane.control.StopListTool;
import com.tutorials.controlplane.settings.Check;
import com.tutorials.controlplane.settings.FileChecks;
import com.tutorials.controlplane.settings.Refused;
import com.tutorials.controlplane.settings.SettingsFile;
import com.tutorials.controlplane.settings.StopList;
import com.tutorials.controlplane.settings.TrustedKeys;
import com.tutorials.controlplane.store.ObjectStore;
import com.tutorials.controlplane.store.StoreException;
import com.tutorials.controlplane.store.StoredObject;
import com.tutorials.controlplane.support.StepHook;
import com.tutorials.controlplane.support.TimeSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Keeps the settings of one data server up to date. It runs next to the requests and never inside
 * one. In every round it reads the whole file, checks it, saves it on disk and swaps it in,
 * whether it has changed or not. If anything is wrong, the server goes on with what it has.
 *
 * @author Animesh Kumar Dubey
 */
public final class Agent {

    /** Every round comes after the interval, give or take this share of it. */
    static final double JITTER = 0.2;
    /** Name of the settings on the disk. */
    public static final String SETTINGS = "settings.bin";
    /** Name of the stop list on the disk. */
    public static final String STOP_LIST = "stop-list.bin";

    /**
     * What belongs to one server.
     *
     * @param server      its name
     * @param disk        its disk
     * @param pollMs      time between two rounds
     * @param builtIn     the settings file from the release image, or null
     * @param checks      decides about settings files
     * @param stopListKey signs stop lists
     */
    public record Config(String server, Disk disk, long pollMs, byte[] builtIn, FileChecks checks,
                         TrustedKeys stopListKey) {
    }

    /** What a round came to. */
    public enum Outcome {
        /** The file is on disk and in use. */
        IN_USE,
        /** The file was refused; see {@link Agent#problem()}. */
        REFUSED,
        /** The object store did not answer, or has no file. */
        NO_FILE,
        /** The file is good but could not be saved, so it is not used. */
        NOT_SAVED
    }

    private final Config config;
    private final ObjectStore store;
    private final TimeSource clock;
    private final Random random;
    private final StepHook hook;
    private final AtomicReference<Live> live = new AtomicReference<>();
    private final AtomicReference<StopList> stopList = new AtomicReference<>();
    private final Map<Outcome, Long> rounds = new EnumMap<>(Outcome.class);
    private final Map<Check, Long> refusals = new EnumMap<>(Check.class);
    private volatile String problem = "";

    /**
     * Creates the agent. It does nothing before {@link #start}.
     *
     * @param config what belongs to the server
     * @param store  the object store
     * @param clock  the clock of the server
     * @param random for the jitter
     * @param hook   called after each step that leaves something on the disk
     */
    public Agent(Config config, ObjectStore store, TimeSource clock, Random random, StepHook hook) {
        this.config = config;
        this.store = store;
        this.clock = clock;
        this.random = random;
        this.hook = hook;
    }

    /**
     * Cold start: looks at the copy on disk, at the copy in the release image and at the object store, and
     * takes the newest good one. The store is asked once. If it does not answer, the server starts
     * without it. If there is nothing good at all, the server is not ready, and later rounds may change that.
     *
     * @return true if the server can take requests now
     */
    public boolean start() {
        Live disk = candidate(config.disk().load(SETTINGS, config.checks().layout().fileSize()).orElse(null),
                Live.Source.DISK, null);
        Live image = candidate(config.builtIn(), Live.Source.IMAGE, null);
        Live local = disk == null || image != null && image.version() > disk.version() ? image : disk;
        if (local != null && !use(local)) {
            // The image is the newest, and the disk is full. The copy that is on the disk already is good, too. With
            // none there, the image may be used as it is: it is part of the release, so a restart finds it again.
            live.set(disk == null ? image : disk);
        }
        // The file from the store is measured against the local one: it must not be older or suddenly half empty.
        poll();
        config.disk().load(STOP_LIST, StopList.FILE_SIZE).ifPresent(this::useStopList);
        pollStopList();
        return ready();
    }

    private Live candidate(byte[] bytes, Live.Source source, Live current) {
        if (bytes == null) {
            return null;
        }
        try {
            return new Live(config.checks().check(bytes, current == null ? null : current.file()), source);
        } catch (Refused e) {
            refused(e, source);
            return null;
        }
    }

    private void refused(Refused e, Live.Source source) {
        problem = source.name().toLowerCase() + ": " + e.check().name().toLowerCase() + ": " + e.getMessage();
        synchronized (rounds) {
            refusals.merge(e.check(), 1L, Long::sum);
        }
    }

    /** The pointer, then the file. One attempt each. */
    private Optional<byte[]> download() {
        try {
            Optional<Pointer> pointer = store.get(Pointer.name(config.checks().group()))
                    .flatMap(o -> Pointer.parse(o.bytes()));
            Optional<StoredObject> file = pointer.isEmpty() ? Optional.empty() : store.get(pointer.get().object());
            if (file.isEmpty()) {
                problem = "store: there is no settings file";
            }
            return file.map(StoredObject::bytes);
        } catch (StoreException e) {
            problem = "store: " + e.getMessage();
            return Optional.empty();
        }
    }

    /**
     * One round for the settings. The same work every time: no "has it changed?", because a way that is
     * only taken on busy days is a way that nobody has tested.
     *
     * @return what came of it
     */
    public Outcome poll() {
        Optional<byte[]> bytes = download();
        Outcome outcome = Outcome.NO_FILE;
        if (bytes.isPresent()) {
            Live next = candidate(bytes.get(), Live.Source.STORE, live.get());
            outcome = next == null ? Outcome.REFUSED : use(next) ? Outcome.IN_USE : Outcome.NOT_SAVED;
        }
        synchronized (rounds) {
            rounds.merge(outcome, 1L, Long::sum);
        }
        return outcome;
    }

    /**
     * First the disk, then the requests. The other way round, a server could serve version 8, lose its
     * power, and come back with version 7.
     */
    private boolean use(Live next) {
        try {
            if (next.source() != Live.Source.DISK) {
                config.disk().save(SETTINGS, next.file().bytes());
            }
        } catch (IOException e) {
            problem = "disk: version " + next.version() + " cannot be saved: " + e;
            return false;
        }
        live.set(next);
        hook.after("the new version is in use");
        if (next.source() == Live.Source.STORE) {
            problem = "";
        }
        return true;
    }

    /**
     * One round for the stop list.
     *
     * @return true if a good list came from the store
     */
    public boolean pollStopList() {
        try {
            Optional<StoredObject> object = store.get(StopListTool.OBJECT);
            if (object.isPresent() && useStopList(object.get().bytes())) {
                config.disk().save(STOP_LIST, object.get().bytes());
                return true;
            }
        } catch (IOException e) {
            // The store is away or the disk is full. A key that shall stop must stop, so the list is used all the same.
            return false;
        }
        return false;
    }

    private boolean useStopList(byte[] bytes) {
        try {
            stopList.set(StopList.check(bytes, config.stopListKey(), stopList.get()));
            return true;
        } catch (Refused e) {
            problem = "stop list: " + e.check().name().toLowerCase() + ": " + e.getMessage();
            return false;
        }
    }

    /**
     * Tells the control plane what this server does. If that fails, nothing happens.
     *
     * @param counts see {@link DataGateway#sinceLastChange}
     */
    public void report(long[] counts) {
        Live now = live.get();
        try {
            store.put(Report.PREFIX + config.server(), new Report(config.server(), config.checks().group(),
                    now == null ? 0 : now.version(), counts[0], counts[1], counts[2], problem, clock.nowMs()).text()
                    .getBytes(StandardCharsets.UTF_8));
        } catch (StoreException e) {
            // The next report will do.
        }
    }

    /**
     * The time until the next round. The jitter keeps the servers from asking in step, for example after they
     * were all started at once. After a failure it is just as long: asking more often does not repair a store.
     *
     * @return milliseconds
     */
    public long nextDelayMs() {
        return Math.round(config.pollMs() * (1 - JITTER + 2 * JITTER * random.nextDouble()));
    }

    /** @return the settings to serve from, or null while there are none */
    public Live live() {
        return live.get();
    }

    /** @return hashes of the keys that must not be accepted any more */
    public Set<String> stopped() {
        StopList now = stopList.get();
        return now == null ? Set.of() : now.hashes();
    }

    /** @return version of the stop list, 0 if there is none */
    public long stopListVersion() {
        StopList now = stopList.get();
        return now == null ? 0 : now.version();
    }

    /** @return whether the server may get requests */
    public boolean ready() {
        return live.get() != null;
    }

    /** @return what is wrong right now, or an empty text */
    public String problem() {
        return problem;
    }

    /** @return the age of the settings in use, 0 while there are none. To be watched, never to be acted on */
    public long ageMs() {
        Live now = live.get();
        return now == null ? 0 : clock.nowMs() - now.file().writtenAt();
    }

    /** @return rounds so far by outcome */
    public Map<Outcome, Long> rounds() {
        synchronized (rounds) {
            return new EnumMap<>(rounds);
        }
    }

    /** @return refused settings files so far by check */
    public Map<Check, Long> refusals() {
        synchronized (rounds) {
            return new EnumMap<>(refusals);
        }
    }

    /** @return what belongs to this server */
    public Config config() {
        return config;
    }
}
