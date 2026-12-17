package unit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.payments.support.ManualClock;
import com.tutorials.payments.webhook.WebhookEvent;
import com.tutorials.payments.webhook.WebhookSigner;
import com.tutorials.payments.webhook.WebhookVerificationException;
import com.tutorials.payments.webhook.WebhookVerificationException.Reason;
import com.tutorials.payments.webhook.WebhookVerifier;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 5: webhook signatures with HMAC-SHA256 and a timestamp tolerance.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class WebhookVerifierTest {

    private static final String BODY = "{\"id\":\"evt_1\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_1\","
            + "\"paymentId\":\"pay_1\",\"amountMinor\":2000,\"currency\":\"USD\"}";
    private final ManualClock clock = new ManualClock(Instant.parse("2026-05-01T09:00:00Z"));
    private final long now = clock.instant().getEpochSecond();
    private final WebhookSigner signer = new WebhookSigner("whsec_current");
    private final WebhookVerifier verifier = new WebhookVerifier(List.of("whsec_current"), clock,
            WebhookVerifier.DEFAULT_TOLERANCE);

    private Reason reasonFor(String body, String header) {
        return assertThrows(WebhookVerificationException.class, () -> verifier.verify(body, header)).reason();
    }

    @Test
    void aCorrectlySignedFreshEventIsAccepted() {
        assertDoesNotThrow(() -> verifier.verify(BODY, signer.header(BODY, now)));
        // The signature is the hex HMAC of "timestamp.body", exactly as the header carries it.
        assertEquals("t=" + now + ",v1=" + signer.signature(BODY, now), signer.header(BODY, now));
        assertEquals(64, signer.signature(BODY, now).length());
    }

    @Test
    void changingOneByteOfTheBodyBreaksTheSignature() {
        String header = signer.header(BODY, now);
        assertEquals(Reason.NO_VALID_SIGNATURE, reasonFor(BODY.replace("2000", "9000"), header));
        // Even whitespace counts: verify the raw bytes, never a re-serialised parse.
        assertEquals(Reason.NO_VALID_SIGNATURE, reasonFor(BODY + " ", header));
    }

    @Test
    void aSignatureMadeWithAnotherSecretIsRejected() {
        assertEquals(Reason.NO_VALID_SIGNATURE, reasonFor(BODY, new WebhookSigner("whsec_attacker").header(BODY, now)));
    }

    @Test
    void timestampsOutsideTheToleranceAreRejectedInBothDirections() {
        assertDoesNotThrow(() -> verifier.verify(BODY, signer.header(BODY, now - 300)));
        assertEquals(Reason.TIMESTAMP_OUTSIDE_TOLERANCE, reasonFor(BODY, signer.header(BODY, now - 301)));
        assertEquals(Reason.TIMESTAMP_OUTSIDE_TOLERANCE, reasonFor(BODY, signer.header(BODY, now + 301)));
    }

    @Test
    void missingOrMalformedHeadersAreRejectedBeforeAnyHmac() {
        assertEquals(Reason.MISSING_HEADER, reasonFor(BODY, null));
        assertEquals(Reason.MALFORMED_HEADER, reasonFor(BODY, "v1=abc"));
        assertEquals(Reason.MALFORMED_HEADER, reasonFor(BODY, "t=soon,v1=abc"));
        assertEquals(Reason.MALFORMED_HEADER, reasonFor(BODY, "t=" + now));
    }

    @Test
    void duringRotationEitherSecretAndAnyOfSeveralSignaturesIsAccepted() {
        WebhookVerifier rotating = new WebhookVerifier(List.of("whsec_new", "whsec_current"), clock,
                WebhookVerifier.DEFAULT_TOLERANCE);
        assertDoesNotThrow(() -> rotating.verify(BODY, signer.header(BODY, now)));
        String both = "t=" + now + ",v1=" + "0".repeat(64) + ",v0=ignored,v1="
                + new WebhookSigner("whsec_new").signature(BODY, now);
        assertDoesNotThrow(() -> rotating.verify(BODY, both));
        assertThrows(IllegalArgumentException.class, () -> new WebhookVerifier(List.of(), clock, Duration.ZERO));
    }

    @Test
    void aVerifiedBodyParsesIntoAnEvent() {
        WebhookEvent e = WebhookEvent.parse(BODY);
        assertEquals(new WebhookEvent("evt_1", "charge.succeeded", "ch_1", "pay_1", 2000, "USD"), e);
        assertThrows(IllegalArgumentException.class, () -> WebhookEvent.parse("{\"id\":\"evt_1\"}"));
    }
}
