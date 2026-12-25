package com.tutorials.controlplane.store;

import com.tutorials.controlplane.http.Door;
import com.tutorials.controlplane.http.Http;
import java.io.IOException;
import java.util.Map;
import java.util.Optional;

/**
 * Puts an {@link ObjectStore} behind HTTP: {@code GET}, {@code PUT} and {@code DELETE
 * /objects/<name>}, and {@code GET /list/<prefix>}. {@code If-Match} and {@code If-None-Match: *} turn
 * a PUT into {@link ObjectStore#putIf}, as in S3.
 *
 * @author Animesh Kumar Dubey
 */
public final class ObjectStoreServer {

    private ObjectStoreServer() {
    }

    /**
     * Starts the server on a free port.
     *
     * @param store   where the objects are
     * @param rights  who may do what
     * @param largest the longest object that anybody may write, in bytes
     * @return the open door
     * @throws IOException if there is no port
     */
    public static Door open(ObjectStore store, StoreRights rights, int largest) throws IOException {
        return new Door(0, largest, request -> request.body().length > largest
                ? Http.Reply.text(413, "too large") : answer(store, rights, request));
    }

    private static Http.Reply answer(ObjectStore store, StoreRights rights, Http.Request request) {
        String[] part = request.path().split("/", 3);
        if (part.length != 3 || !part[1].equals("objects") && !part[1].equals("list")) {
            return Http.Reply.text(404, "no such path");
        }
        String name = part[2];
        int status = rights.status(request.bearer(), !request.method().equals("GET"), name);
        if (status != 200) {
            return Http.Reply.text(status, "not allowed");
        }
        try {
            return part[1].equals("list") ? Http.Reply.text(200, String.join("\n", store.list(name)))
                    : object(store, request, name);
        } catch (StoreException e) {
            return Http.Reply.text(500, e.getMessage());
        }
    }

    private static Http.Reply object(ObjectStore store, Http.Request request, String name) throws StoreException {
        switch (request.method()) {
            case "GET" -> {
                Optional<StoredObject> object = store.get(name);
                return object.isEmpty() ? Http.Reply.text(404, "no such object")
                        : new Http.Reply(200, "application/octet-stream", object.get().bytes(),
                                Map.of("ETag", object.get().tag()));
            }
            case "PUT" -> {
                String tag = request.header("If-Match");
                if (tag == null && !"*".equals(request.header("If-None-Match"))) {
                    store.put(name, request.body());
                    return Http.Reply.text(200, "stored");
                }
                return store.putIf(name, request.body(), tag) ? Http.Reply.text(200, "stored")
                        : Http.Reply.text(412, "somebody else was faster");
            }
            case "DELETE" -> {
                store.delete(name);
                return Http.Reply.text(200, "deleted");
            }
            default -> {
                return Http.Reply.text(405, "use GET, PUT or DELETE");
            }
        }
    }
}
