package integration;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java15.eddsa.EdDsaExample;
import com.tutorials.java15.hiddenclasses.HiddenClassesExample;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PublicKey;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration scenario: a "signed plugin" loader that combines two Java 15 security / runtime
 * features. The plugin's class bytes are signed with Ed25519 (JEP 339); the loader verifies the
 * signature and only then defines the bytes as a hidden class (JEP 371), so the plugin is not
 * reachable by name from the rest of the application.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class SignedPluginIntegrationTest {

    /** Verifies first, defines second; never defines unverified bytes. */
    static Class<?> loadSigned(byte[] classBytes, byte[] signature, PublicKey trusted)
            throws GeneralSecurityException, IllegalAccessException {
        if (!EdDsaExample.verify(trusted, classBytes, signature)) {
            throw new SecurityException("plugin signature does not verify");
        }
        return HiddenClassesExample.defineHidden(classBytes);
    }

    @Test
    void signedPluginLoadsAsHiddenClass() throws Exception {
        KeyPair publisher = EdDsaExample.newKeyPair();
        byte[] bytes = HiddenClassesExample.templateBytes();
        byte[] signature = EdDsaExample.sign(publisher.getPrivate(), bytes);

        Class<?> plugin = loadSigned(bytes, signature, publisher.getPublic());
        assertTrue(plugin.isHidden());
    }

    @Test
    void tamperedPluginIsRefusedBeforeDefinition() throws Exception {
        KeyPair publisher = EdDsaExample.newKeyPair();
        byte[] bytes = HiddenClassesExample.templateBytes();
        byte[] signature = EdDsaExample.sign(publisher.getPrivate(), bytes);
        byte[] tampered = bytes.clone();
        tampered[tampered.length - 1] ^= 1; // flip one bit
        SecurityException e = assertThrows(SecurityException.class,
                () -> loadSigned(tampered, signature, publisher.getPublic()));
        assertEquals("plugin signature does not verify", e.getMessage());
    }

    @Test
    void pluginSignedByAnotherKeyIsRefused() throws Exception {
        KeyPair publisher = EdDsaExample.newKeyPair();
        KeyPair attacker = EdDsaExample.newKeyPair();
        byte[] bytes = HiddenClassesExample.templateBytes();
        byte[] forged = EdDsaExample.sign(attacker.getPrivate(), bytes);
        assertThrows(SecurityException.class, () -> loadSigned(bytes, forged, publisher.getPublic()));
    }

    /** Deterministic EdDSA: a build server can re-sign and get byte-identical signatures. */
    @Test
    void resigningGivesTheSameSignature() throws Exception {
        KeyPair publisher = EdDsaExample.newKeyPair();
        byte[] bytes = HiddenClassesExample.templateBytes();
        assertArrayEquals(EdDsaExample.sign(publisher.getPrivate(), bytes),
                EdDsaExample.sign(publisher.getPrivate(), bytes));
    }
}
