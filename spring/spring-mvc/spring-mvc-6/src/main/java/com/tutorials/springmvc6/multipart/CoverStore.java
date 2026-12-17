package com.tutorials.springmvc6.multipart;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory storage of cover images, keyed by book id.
 *
 * @author Animesh Kumar Dubey
 */
@Component
public class CoverStore {

    /**
     * A stored cover.
     *
     * @param info  the metadata returned to clients
     * @param bytes the image (records with arrays compare by reference; fine for storage)
     */
    public record StoredCover(CoverInfo info, byte[] bytes) {
    }

    private final Map<Long, StoredCover> covers = new ConcurrentHashMap<>();

    /**
     * @param cover the cover to store (replaces an existing one)
     */
    public void put(StoredCover cover) {
        covers.put(cover.info().bookId(), cover);
    }

    /**
     * @param bookId the book id
     * @return the cover, if one was uploaded
     */
    public Optional<StoredCover> get(long bookId) {
        return Optional.ofNullable(covers.get(bookId));
    }
}
