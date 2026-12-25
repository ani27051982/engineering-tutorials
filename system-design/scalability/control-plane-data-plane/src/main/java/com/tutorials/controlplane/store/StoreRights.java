package com.tutorials.controlplane.store;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

/**
 * Who may do what in the store. Everybody with a password may read. A data server may write its
 * own report and nothing else, so a data server that somebody has broken into cannot touch the
 * settings of the others.
 *
 * @author Animesh Kumar Dubey
 */
public final class StoreRights {

    private final Map<String, String> writable = new HashMap<>();

    /**
     * Adds a user of the store.
     *
     * @param password its password, a long random text
     * @param writes   the object that it may write; with a star at the end, all objects that begin like this
     * @return this
     */
    public StoreRights allow(String password, String writes) {
        writable.put(password, writes);
        return this;
    }

    /**
     * Decides about a call.
     *
     * @param password what the caller sent, or null
     * @param writes   whether it wants to write or delete
     * @param name     the object
     * @return 200, 401 for an unknown caller, or 403
     */
    public int status(String password, boolean writes, String name) {
        String sent = password == null ? "" : password;
        for (Map.Entry<String, String> user : writable.entrySet()) {
            // Compares in constant time: the time of the answer must not tell how much of a guess was right.
            if (MessageDigest.isEqual(user.getKey().getBytes(StandardCharsets.UTF_8),
                    sent.getBytes(StandardCharsets.UTF_8))) {
                String mine = user.getValue();
                boolean may = mine.endsWith("*") ? name.startsWith(mine.substring(0, mine.length() - 1))
                        : name.equals(mine);
                return !writes || may ? 200 : 403;
            }
        }
        return 401;
    }
}
