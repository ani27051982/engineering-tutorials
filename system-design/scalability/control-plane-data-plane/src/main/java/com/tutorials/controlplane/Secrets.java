package com.tutorials.controlplane;

import com.tutorials.controlplane.settings.SigningKey;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * All secrets of the system. Each is given by an environment variable or made up at the start, and
 * none is in a file of this repository. In production every part would only get its own ones.
 *
 * @param settings signs settings files; only the publisher needs it
 * @param stopList signs stop lists; only the stop list tool needs it
 * @param admin    signs the logins of the admin gateway
 * @param stopDoor signs the logins of the stop list tool
 * @param hop      signs the calls from gateways to backends; the first one signs, all are accepted
 * @author Animesh Kumar Dubey
 */
public record Secrets(SigningKey settings, SigningKey stopList, byte[] admin, byte[] stopDoor, List<byte[]> hop) {

    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * Reads the secrets.
     *
     * @param env {@code SETTINGS_SIGNING_KEY} and {@code STOP_LIST_SIGNING_KEY} as {@link SigningKey#toText}
     *            writes them; {@code ADMIN_LOGIN_KEY}, {@code STOP_LIST_LOGIN_KEY} and {@code HOP_KEYS}
     *            (several with commas) in base64
     * @return the secrets, random where the variable is missing
     */
    public static Secrets from(Map<String, String> env) {
        return new Secrets(signing(env.get("SETTINGS_SIGNING_KEY")), signing(env.get("STOP_LIST_SIGNING_KEY")),
                shared(env.get("ADMIN_LOGIN_KEY")), shared(env.get("STOP_LIST_LOGIN_KEY")),
                env.containsKey("HOP_KEYS")
                        ? Arrays.stream(env.get("HOP_KEYS").split(",")).map(Secrets::shared).toList()
                        : List.of(random()));
    }

    private static SigningKey signing(String text) {
        return text == null ? SigningKey.generate() : SigningKey.parse(text);
    }

    private static byte[] shared(String text) {
        if (text == null) {
            return random();
        }
        byte[] key = Base64.getDecoder().decode(text);
        if (key.length < 32) {
            throw new IllegalArgumentException("a shared key needs at least 32 bytes");
        }
        return key;
    }

    private static byte[] random() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    /** @return a text that nobody can guess, for keys, passwords and one-time numbers */
    public static String randomText() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random());
    }
}
