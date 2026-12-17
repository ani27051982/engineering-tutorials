package regression;

import com.tutorials.java24.aotcache.AotCacheExample;
import com.tutorials.java24.classfile.ClassFileApiExample;
import com.tutorials.java24.gatherers.GatherersExample;
import com.tutorials.java24.jvmfeatures.JvmFeaturesExample;
import com.tutorials.java24.nativeaccess.NativeAccessExample;
import com.tutorials.java24.newapis.NewApisExample;
import com.tutorials.java24.postquantum.PostQuantumCryptoExample;
import com.tutorials.java24.securitymanager.SecurityManagerExample;
import com.tutorials.java24.unsafewarnings.UnsafeMemoryAccessExample;
import com.tutorials.java24.virtualthreads.SynchronizedVirtualThreadsExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every standard (non-preview) demo's printed walkthrough must match
 * its golden file in {@code tests/regression/golden}, so a change in behaviour (ours or the
 * JDK's) shows up as a readable diff. Preview demos have their own class in
 * {@code regression.preview}. Regenerate with {@code make golden} and review the diff.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    @Test
    void streamGatherers() {
        Golden.assertMatches("gatherers", Golden.capture(GatherersExample::demo));
    }

    @Test
    void classFileApi() {
        Golden.assertMatches("classfile", Golden.capture(ClassFileApiExample::demo));
    }

    @Test
    void postQuantumCrypto() {
        Golden.assertMatches("postquantum", Golden.capture(PostQuantumCryptoExample::demo));
    }

    @Test
    void synchronizedVirtualThreads() {
        Golden.assertMatches("virtualthreads", Golden.capture(SynchronizedVirtualThreadsExample::demo));
    }

    @Test
    void aotCache() {
        Golden.assertMatches("aotcache", Golden.capture(AotCacheExample::demo));
    }

    @Test
    void jvmFeatures() {
        Golden.assertMatches("jvmfeatures", Golden.capture(JvmFeaturesExample::demo));
    }

    @Test
    void securityManager() {
        Golden.assertMatches("securitymanager", Golden.capture(SecurityManagerExample::demo));
    }

    @Test
    void unsafeWarnings() {
        Golden.assertMatches("unsafewarnings", Golden.capture(UnsafeMemoryAccessExample::demo));
    }

    @Test
    void nativeAccess() {
        Golden.assertMatches("nativeaccess", Golden.capture(NativeAccessExample::demo));
    }

    @Test
    void newApis() {
        Golden.assertMatches("newapis", Golden.capture(NewApisExample::demo));
    }
}
