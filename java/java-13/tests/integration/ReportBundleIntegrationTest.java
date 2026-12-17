package integration;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java13.bytebuffer.ByteBufferBulkExample;
import com.tutorials.java13.reiwa.ReiwaEraExample;
import com.tutorials.java13.textblockapi.TextBlockStringMethodsExample;
import com.tutorials.java13.xml.NamespaceAwareXmlExample;
import com.tutorials.java13.zipfs.ZipFileSystemExample;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;

/**
 * A realistic small scenario that uses the standard Java 13 APIs together: an export job packs a
 * "report bundle" (a zip with an XML manifest, a text report and a binary header) and an import
 * job opens it again.
 *
 * <ul>
 *   <li>{@code FileSystems.newFileSystem(Path)} (zipfs) writes and reads the bundle;</li>
 *   <li>{@code String.formatted} and {@code stripIndent} build the report text from an indented
 *       template, as a text block would at compile time;</li>
 *   <li>{@code DocumentBuilderFactory.newDefaultNSInstance()} reads the namespaced manifest;</li>
 *   <li>{@code ByteBuffer.get(int, byte[])} reads fields of the binary header at fixed offsets
 *       without moving the buffer's position;</li>
 *   <li>the report date is also printed in the Japanese calendar (era Reiwa).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ReportBundleIntegrationTest {

    /** Manifest in the inventory namespace that {@link NamespaceAwareXmlExample} understands. */
    private static final String MANIFEST = "<inv:inventory xmlns:inv=\"" + NamespaceAwareXmlExample.INVENTORY_NS + "\">"
            + "<inv:item sku=\"R-2020\">report.txt</inv:item><inv:item sku=\"H-0001\">header.bin</inv:item>"
            + "</inv:inventory>";

    /** Export then import: every part of the bundle survives the round trip through the zip. */
    @Test
    void exportAndImportBundle(@TempDir Path dir) throws Exception {
        LocalDate day = LocalDate.of(2020, 1, 15);

        // Export: the template is indented like source code; stripIndent removes the incidental part.
        // The last line "    " plays the role of a text block's closing delimiter: a blank last
        // line takes part in finding the common indentation (a bare "\n" at the end would count
        // as a line with zero indentation, and nothing would be stripped).
        String template = "    Report for %s (%s)\n      items: %d\n    end\n    ";
        String report = TextBlockStringMethodsExample.stripIndent(
                TextBlockStringMethodsExample.formatted(template, day, ReiwaEraExample.format(day), 2));
        // Binary header: 4 bytes magic, 2 bytes version, then the item count.
        String header = "RPT1" + "13" + "02";
        Path zip = ZipFileSystemExample.create(dir.resolve("bundle.zip"), Map.of(
                "manifest.xml", MANIFEST,
                "report.txt", report,
                "header.bin", header));

        // Import: list, parse the manifest by namespace, read the header fields by offset.
        assertEquals(List.of("/header.bin (8 bytes)", "/manifest.xml (" + MANIFEST.length() + " bytes)",
                "/report.txt (" + report.getBytes(StandardCharsets.UTF_8).length + " bytes)"),
                ZipFileSystemExample.list(zip));
        Document manifest = NamespaceAwareXmlExample.parse(
                javax.xml.parsers.DocumentBuilderFactory.newDefaultNSInstance(),
                ZipFileSystemExample.read(zip, "manifest.xml"));
        assertEquals(2, NamespaceAwareXmlExample.countItemsByNamespace(manifest));
        assertEquals("R-2020,H-0001", NamespaceAwareXmlExample.skus(manifest));

        ByteBuffer buffer = ByteBuffer.wrap(ZipFileSystemExample.read(zip, "header.bin").getBytes(StandardCharsets.US_ASCII));
        assertArrayEquals("RPT1".getBytes(StandardCharsets.US_ASCII), ByteBufferBulkExample.readAt(buffer, 0, 4));
        assertArrayEquals("02".getBytes(StandardCharsets.US_ASCII), ByteBufferBulkExample.readAt(buffer, 6, 2));
        assertEquals(0, buffer.position(), "absolute reads leave the position alone");

        assertEquals("Report for 2020-01-15 (Reiwa 2-01-15)\n  items: 2\nend\n", ZipFileSystemExample.read(zip, "report.txt"));
    }

    /** Re-exporting replaces one entry in place; the other entries are untouched. */
    @Test
    void updateOneEntryInPlace(@TempDir Path dir) throws Exception {
        Path zip = ZipFileSystemExample.create(dir.resolve("bundle.zip"), Map.of("manifest.xml", MANIFEST, "report.txt", "v1"));
        byte[] manifestBefore = ZipFileSystemExample.read(zip, "manifest.xml").getBytes(StandardCharsets.UTF_8);
        ZipFileSystemExample.put(zip, "report.txt", "v2");
        assertEquals("v2", ZipFileSystemExample.read(zip, "report.txt"));
        assertArrayEquals(manifestBefore, ZipFileSystemExample.read(zip, "manifest.xml").getBytes(StandardCharsets.UTF_8));
    }
}
