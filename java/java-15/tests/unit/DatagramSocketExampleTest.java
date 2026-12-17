package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java15.datagramsocket.DatagramSocketExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link DatagramSocketExample}: the reimplemented DatagramSocket keeps the old
 * contract (loopback delivery, UTF-8 payloads, truncation to the receive buffer, empty datagrams).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DatagramSocketExampleTest {

    @Test
    void loopbackRoundTrip() {
        assertEquals("hello", DatagramSocketExample.roundTrip("hello"));
    }

    @Test
    void multiByteCharacters() {
        assertEquals("grüße €", DatagramSocketExample.roundTrip("grüße €"));
    }

    @Test
    void oversizedDatagramIsTruncated() {
        assertEquals("ab", DatagramSocketExample.roundTripWithBuffer("abcdef", 2));
    }

    @Test
    void emptyDatagramIsDelivered() {
        assertEquals("", DatagramSocketExample.roundTrip(""));
    }
}
