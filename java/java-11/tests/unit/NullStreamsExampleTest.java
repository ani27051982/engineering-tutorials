package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java11.iostreams.NullStreamsExample;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link NullStreamsExample}: the null streams, readNBytes(int) and writeBytes.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class NullStreamsExampleTest {

    /** nullInputStream is empty; nullOutputStream swallows everything. */
    @Test
    void nullStreamsCopy() throws IOException {
        assertEquals(0, NullStreamsExample.copy(InputStream.nullInputStream(), new ByteArrayOutputStream()));
        assertEquals(3, NullStreamsExample.copy(new ByteArrayInputStream(new byte[3]), OutputStream.nullOutputStream()));
        assertEquals(-1, InputStream.nullInputStream().read());
    }

    /** The report goes to a real writer or nowhere, with the same code. */
    @Test
    void reportToRealOrNullWriter() {
        StringWriter real = new StringWriter();
        assertEquals(2, NullStreamsExample.writeReport(real, "a", "b"));
        assertEquals("a\nb\n", real.toString());
        assertEquals(2, NullStreamsExample.writeReport(Writer.nullWriter(), "a", "b"));
    }

    /** nullReader reads as empty text. */
    @Test
    void nullReaderIsEmpty() {
        assertEquals("", NullStreamsExample.readAll(Reader.nullReader()));
    }

    /** Closed null streams fail like real ones. */
    @Test
    void closedNullStreamsThrow() throws IOException {
        OutputStream out = OutputStream.nullOutputStream();
        out.close();
        assertThrows(IOException.class, () -> out.write(1));
        Writer writer = Writer.nullWriter();
        writer.close();
        assertThrows(IOException.class, () -> writer.write("x"));
    }

    /** readNBytes(int): fewer bytes at end of stream; negative length is an error. */
    @Test
    void readNBytes() {
        byte[] data = {1, 2, 3};
        assertArrayEquals(new byte[] {1, 2}, NullStreamsExample.head(data, 2));
        assertArrayEquals(data, NullStreamsExample.head(data, 10));
        assertArrayEquals(new byte[0], NullStreamsExample.head(data, 0));
        assertThrows(IllegalArgumentException.class, () -> NullStreamsExample.head(data, -1));
    }

    /** writeBytes appends whole arrays. */
    @Test
    void writeBytesConcatenates() {
        assertArrayEquals(new byte[] {1, 2, 3}, NullStreamsExample.concat(new byte[] {1}, new byte[] {2, 3}));
        assertArrayEquals(new byte[0], NullStreamsExample.concat(new byte[0], new byte[0]));
    }

    /** An IOException from a closed stream comes out of the helpers as UncheckedIOException. */
    @Test
    void helpersWrapIoFailures() throws IOException {
        InputStream closedIn = InputStream.nullInputStream();
        closedIn.close();
        assertThrows(UncheckedIOException.class, () -> NullStreamsExample.copy(closedIn, new ByteArrayOutputStream()));

        Writer closedWriter = Writer.nullWriter();
        closedWriter.close();
        assertThrows(UncheckedIOException.class, () -> NullStreamsExample.writeReport(closedWriter, "a"));

        Reader closedReader = Reader.nullReader();
        closedReader.close();
        assertThrows(UncheckedIOException.class, () -> NullStreamsExample.readAll(closedReader));
    }
}
