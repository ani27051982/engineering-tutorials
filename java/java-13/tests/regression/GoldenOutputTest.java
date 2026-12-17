package regression;

import com.tutorials.java13.bytebuffer.ByteBufferBulkExample;
import com.tutorials.java13.jvm.JvmFeaturesExample;
import com.tutorials.java13.reiwa.ReiwaEraExample;
import com.tutorials.java13.socket.LegacySocketExample;
import com.tutorials.java13.textblockapi.TextBlockStringMethodsExample;
import com.tutorials.java13.xml.NamespaceAwareXmlExample;
import com.tutorials.java13.zipfs.ZipFileSystemExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every standard (non-preview) demo's printed walkthrough must match its
 * golden file, so a change in behaviour (ours or the JDK's) shows up as a readable diff.
 *
 * <p>The two preview demos (text blocks, switch with yield) have their own class,
 * {@link PreviewGoldenOutputTest}, so that this one stays readable on its own. Regenerate the
 * files with {@code make golden} and review the diff before committing.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    /** ByteBuffer absolute bulk get/put and slice(index, length). */
    @Test
    void byteBuffer() {
        Golden.assertMatches("bytebuffer", Golden.capture(ByteBufferBulkExample::demo));
    }

    /** FileSystems.newFileSystem(Path) for zip files. */
    @Test
    void zipFileSystem() {
        Golden.assertMatches("zipfs", Golden.capture(ZipFileSystemExample::demo));
    }

    /** String.stripIndent / translateEscapes / formatted. */
    @Test
    void textBlockStringMethods() {
        Golden.assertMatches("textblockapi", Golden.capture(TextBlockStringMethodsExample::demo));
    }

    /** Namespace-aware DocumentBuilderFactory factories. */
    @Test
    void namespaceAwareXml() {
        Golden.assertMatches("xml", Golden.capture(NamespaceAwareXmlExample::demo));
    }

    /** Japanese era Reiwa and Unicode 12.1. */
    @Test
    void reiwaEra() {
        Golden.assertMatches("reiwa", Golden.capture(ReiwaEraExample::demo));
    }

    /** The reimplemented socket API, used exactly as before. */
    @Test
    void legacySocket() {
        Golden.assertMatches("socket", Golden.capture(LegacySocketExample::demo));
    }

    /** Dynamic CDS and ZGC uncommit command lines. */
    @Test
    void jvmFeatures() {
        Golden.assertMatches("jvm", Golden.capture(JvmFeaturesExample::demo));
    }
}
