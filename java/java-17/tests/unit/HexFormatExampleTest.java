package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java17.hexformat.HexFormatExample;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link HexFormatExample}: formatting and parsing with {@code java.util.HexFormat}
 * (new in Java 17), including the error cases of the parser.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class HexFormatExampleTest {

    /** Formatting and parsing a MAC address round-trips; parsing accepts either case. */
    @Test
    void macAddressRoundTrip() {
        byte[] mac = {(byte) 0xde, (byte) 0xad, (byte) 0xbe, (byte) 0xef, 0, 1};
        assertEquals("DE:AD:BE:EF:00:01", HexFormatExample.macAddress(mac));
        assertArrayEquals(mac, HexFormatExample.parseMac("DE:AD:BE:EF:00:01"));
        assertArrayEquals(mac, HexFormatExample.parseMac("de:ad:be:ef:00:01"));
    }

    /** The wrong number of bytes is our own validation error. */
    @Test
    void macAddressMustHaveSixBytes() {
        assertThrows(IllegalArgumentException.class, () -> HexFormatExample.parseMac("00:11"));
    }

    /** A wrong delimiter or a non-hex digit is the parser's IllegalArgumentException. */
    @Test
    void malformedMacIsRejectedByTheParser() {
        assertThrows(IllegalArgumentException.class, () -> HexFormatExample.parseMac("00-11-22-33-44-55"));
        assertThrows(IllegalArgumentException.class, () -> HexFormatExample.parseMac("zz:11:22:33:44:55"));
    }

    /** The prefix is applied to every byte, the delimiter only between bytes. */
    @Test
    void cArrayUsesPrefixPerByte() {
        assertEquals("0x41", HexFormatExample.cArray(new byte[] {0x41}));
        assertEquals("0x00, 0xff", HexFormatExample.cArray(new byte[] {0, -1}));
        assertEquals("", HexFormatExample.cArray(new byte[0]));
    }

    /** toHexDigits(int) always gives 8 digits (two's complement for negatives). */
    @Test
    void int32IsZeroPaddedTwosComplement() {
        assertEquals("00000000", HexFormatExample.int32(0));
        assertEquals("80000000", HexFormatExample.int32(Integer.MIN_VALUE));
        assertEquals(-1, HexFormatExample.parseInt32("ffffffff"));
        assertEquals(255, HexFormatExample.parseInt32("FF"));
    }

    /** fromHexDigits rejects more than 8 digits for an int. */
    @Test
    void parseInt32RejectsTooManyDigits() {
        assertThrows(IllegalArgumentException.class, () -> HexFormatExample.parseInt32("123456789"));
        assertThrows(IllegalArgumentException.class, () -> HexFormatExample.parseInt32("12g4"));
    }

    /** The dump shows offsets, padded hex columns and printable characters. */
    @Test
    void dumpFormatsRows() {
        String dump = HexFormatExample.dump("AB\n".getBytes(StandardCharsets.US_ASCII));
        assertEquals("0000  41 42 0a                 |AB.|\n", dump);
        assertEquals("", HexFormatExample.dump(new byte[0]));
        // DEL (0x7f) and bytes above ASCII are not printable either
        assertEquals("0000  7e 7f e9                 |~..|\n",
                HexFormatExample.dump(new byte[] {0x7e, 0x7f, (byte) 0xe9}));
    }
}
