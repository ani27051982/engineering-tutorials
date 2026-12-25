package com.tutorials.controlplane.control;

import com.tutorials.controlplane.support.Hashing;
import com.tutorials.controlplane.support.Json;
import com.tutorials.controlplane.support.TimeSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;

/**
 * Login tokens of operators: who, which role and until when, signed with HMAC-SHA256. They have
 * nothing to do with the keys of the customers, and neither side accepts the other's. A company
 * would get such tokens from its single sign-on; here {@link #issue} plays that part.
 *
 * @author Animesh Kumar Dubey
 */
public final class AdminTokens {

    /**
     * Who is calling.
     *
     * @param user name of the operator
     * @param role what they may do
     */
    public record Operator(String user, Role role) {
    }

    private final byte[] key;
    private final TimeSource clock;

    /**
     * Creates the tokens of one door.
     *
     * @param key   the secret of this door
     * @param clock tells when a token has ended
     */
    public AdminTokens(byte[] key, TimeSource clock) {
        this.key = key.clone();
        this.clock = clock;
    }

    /**
     * Makes a token.
     *
     * @param user  name of the operator
     * @param role  what they may do
     * @param ttlMs how long it is good for
     * @return the token
     */
    public String issue(String user, Role role, long ttlMs) {
        String body = Base64.getUrlEncoder().withoutPadding().encodeToString(Json.write(Json.map("user", user,
                "role", role.name(), "until", clock.nowMs() + ttlMs)).getBytes(StandardCharsets.UTF_8));
        return body + "." + signature(body);
    }

    private String signature(String body) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(Hashing.hmac(key, "operator " + body));
    }

    /**
     * Checks a token.
     *
     * @param token what the caller sent, or null
     * @return who it is
     * @throws Rejected with 401 if the token is missing, forged or over
     */
    public Operator check(String token) {
        String[] half = token == null ? new String[0] : token.split("\\.", -1);
        if (half.length != 2 || !MessageDigest.isEqual(half[1].getBytes(StandardCharsets.UTF_8),
                signature(half[0]).getBytes(StandardCharsets.UTF_8))) {
            throw new Rejected(401, "login", "an operator's login token is needed");
        }
        // From here on we read our own text: nobody else could have signed it.
        Map<String, Object> body = Json.parseFlat(new String(Base64.getUrlDecoder().decode(half[0]),
                StandardCharsets.UTF_8));
        if ((Long) body.get("until") <= clock.nowMs()) {
            throw new Rejected(401, "login_expired", "the login has ended, sign in again");
        }
        return new Operator((String) body.get("user"), Role.valueOf((String) body.get("role")));
    }
}
