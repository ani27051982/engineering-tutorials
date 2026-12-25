package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.controlplane.control.Pointer;
import com.tutorials.controlplane.control.Publisher;
import com.tutorials.controlplane.data.Agent;
import com.tutorials.controlplane.settings.FeatureSwitch;
import com.tutorials.controlplane.settings.Group;
import com.tutorials.controlplane.settings.Layout;
import com.tutorials.controlplane.settings.SigningKey;
import com.tutorials.controlplane.support.CrashPlan;
import com.tutorials.controlplane.support.SimulatedCrash;
import com.tutorials.controlplane.support.TimeSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The failures that the design promises to survive, on the real system over HTTP.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class FailureTest {

    @TempDir
    private Path dir;
    private TestPlatform t;

    @BeforeEach
    void start() throws IOException {
        t = new TestPlatform(dir, 50);
        // A change that is not in the release image, so a server that starts from the image would be found out.
        giftCards(1, true);
        t.rounds();
        everybodyServes(2);
    }

    @AfterEach
    void stop() {
        t.close();
    }

    private void giftCards(long expected, boolean on) {
        t.platform.database().commit(expected, t.platform.database().newest().settings().withSwitch("gift-cards",
                new FeatureSwitch("gift-cards", on)), false, true, "test", "");
    }

    private void everybodyServes(long version) throws IOException {
        for (int i = 0; i < 3; i++) {
            TestPlatform.Answer a = t.shop(i, "/catalog/7");
            assertEquals(200, a.status());
            assertEquals("acme", a.text("customer"));
            assertEquals(version % 2 == 0 ? "gift-cards" : "", a.text("features"), "server " + i);
            assertEquals(version, a.raw().headers().firstValueAsLong("X-Settings-Version").orElse(0));
            // What must be refused is still refused. Serving everybody would not be a success.
            assertEquals(401, t.call(t.platform.servers().get(i).address(), "GET", "/orders", t.acme + "x", "")
                    .status());
        }
    }

    private void restartEverything() throws IOException {
        for (int i = 0; i < 3; i++) {
            t.platform.restartServer(i);
        }
    }

    @Test
    void withoutControlPlaneAllServersRestartAndServe() throws IOException {
        t.platform.stopControlPlane();
        restartEverything();
        everybodyServes(2);
        assertEquals(201, t.shop(t.acme, "POST", "/orders").status());
        assertThrows(IOException.class, () -> t.admin(null, "GET", "/admin/settings", ""), "it is really away");
    }

    @Test
    void withoutControlPlaneAndObjectStoreAllServersRestartAndServeFromTheirDisks() throws IOException {
        t.platform.stopControlPlane();
        t.platform.stopStore();
        restartEverything();
        everybodyServes(2);
        assertTrue(t.platform.servers().stream().allMatch(s -> s.health().get("from").equals("disk")));

        // Back again: the servers take up the next version without a restart.
        t.platform.startStore();
        t.platform.startControlPlane();
        giftCards(2, false);
        assertEquals(1, published());
        t.platform.servers().forEach(s -> assertEquals(Agent.Outcome.IN_USE, s.round()));
        everybodyServes(3);
    }

    /** The lease of the publisher that was stopped may have to run out first. */
    private int published() {
        try {
            TestPlatform.await(() -> t.platform.controlPlane().round() == Publisher.Outcome.PUBLISHED, "a publish");
            return 1;
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aNewServerWithoutDiskAndStoreServesFromTheReleaseImage() throws IOException {
        t.platform.stopControlPlane();
        t.platform.stopStore();
        Files.delete(dir.resolve("disk-gateway-2").resolve(Agent.SETTINGS));
        t.platform.restartServer(1);
        assertEquals("image", t.platform.servers().get(1).health().get("from"));
        TestPlatform.Answer a = t.shop(1, "/catalog/7");
        assertEquals(200, a.status());
        assertEquals("", a.text("features"), "the image is older than the change");
        assertEquals("gift-cards", t.shop(2, "/catalog/7").text("features"), "the others are not affected");
    }

    @Test
    void aPublisherThatDiesAfterAnyStepHidesNothingAndBreaksNothing() throws Exception {
        t.platform.stopControlPlane();
        giftCards(2, false);
        int deaths = 0;
        for (int n = 1; ; n++) {
            CrashPlan crash = die(n);
            if (crash == null) {
                break;
            }
            deaths++;
            t.platform.servers().forEach(s -> assertEquals(Agent.Outcome.IN_USE, s.round(),
                    "after " + crash.trace()));
            for (int i = 0; i < 3; i++) {
                long version = t.platform.servers().get(i).agent().live().version();
                assertTrue(version == 2 || version == 3, "version " + version);
                assertEquals(200, t.shop(i, "/catalog/7").status());
            }
        }
        assertEquals(9, deaths, "one for the lease, four for each of the two groups");
        t.platform.servers().forEach(s -> assertEquals(Agent.Outcome.IN_USE, s.round()));
        everybodyServes(3);
        restartEverything();
        everybodyServes(3);
        assertEquals(3, Pointer.parse(t.platform.objects().get(Pointer.name(Group.REST)).orElseThrow().bytes())
                .orElseThrow().version());
    }

    /** Runs a publisher over HTTP until it dies after step n; null if it got to the end. */
    private CrashPlan die(int n) throws InterruptedException {
        CrashPlan[] plan = {null};
        boolean[] finished = {false};
        TestPlatform.await(() -> {
            plan[0] = new CrashPlan(n);
            Publisher p = new Publisher("mortal-" + n, t.platform.database(), t.platform.publisherStore(),
                    Layout.small(), key(), TimeSource.system(), 1, plan[0]);
            try {
                finished[0] = p.cycle() == Publisher.Outcome.PUBLISHED;
                return finished[0];
            } catch (SimulatedCrash dead) {
                return true;
            }
        }, "the lease of the last publisher");
        return finished[0] ? null : plan[0];
    }

    private SigningKey key() {
        return t.secrets.settings();
    }
}
