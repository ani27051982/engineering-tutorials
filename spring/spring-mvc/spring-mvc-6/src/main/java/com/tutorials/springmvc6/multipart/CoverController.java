package com.tutorials.springmvc6.multipart;

import com.tutorials.springmvc6.catalog.BookService;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Set;

/**
 * Upload and download of cover images with {@code multipart/form-data}.
 *
 * <p>{@link RequestPart} binds one part of a multipart request: a file part to
 * {@link MultipartFile}, or a JSON part (with its own {@code Content-Type: application/json}) to
 * an object through the message converters, with {@code @Valid} validation like a request body.
 * One request thus carries a binary file and structured metadata together.
 *
 * <p>Multipart parsing itself is done by the Servlet container (Servlet 3.0+ API, configured
 * with a {@code MultipartConfigElement} in the initializer) through Spring's
 * {@code StandardServletMultipartResolver}; Spring 6 removed the Commons FileUpload resolver.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
public class CoverController {

    /** Accepted image types. */
    static final Set<String> ALLOWED = Set.of(MediaType.IMAGE_PNG_VALUE, MediaType.IMAGE_JPEG_VALUE);

    private final BookService books;
    private final CoverStore store;

    /**
     * @param books catalogue service (to check the book exists)
     * @param store cover storage
     */
    public CoverController(BookService books, CoverStore store) {
        this.books = books;
        this.store = store;
    }

    /**
     * {@code POST /api/books/{id}/cover} with parts "metadata" (JSON) and "image" (file).
     *
     * @param id       book id
     * @param metadata validated JSON part
     * @param image    the file part
     * @return 201 with the stored cover's info
     * @throws IOException if the upload cannot be read
     */
    @PostMapping(path = "/api/books/{id}/cover", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<CoverInfo> upload(@PathVariable long id,
                                            @Valid @RequestPart("metadata") CoverMetadata metadata,
                                            @RequestPart("image") MultipartFile image) throws IOException {
        books.get(id); // 404 problem if the book does not exist
        String type = image.getContentType();
        if (type == null || !ALLOWED.contains(type)) {
            throw new UnsupportedCoverException(String.valueOf(type));
        }
        CoverInfo info = new CoverInfo(id, metadata.altText(), metadata.credit(), type, image.getSize());
        store.put(new CoverStore.StoredCover(info, image.getBytes()));
        return ResponseEntity.status(201).body(info);
    }

    /**
     * {@code GET /api/books/{id}/cover}: the raw image with its media type.
     *
     * @param id book id
     * @return the image bytes
     */
    @GetMapping("/api/books/{id}/cover")
    public ResponseEntity<byte[]> download(@PathVariable long id) {
        CoverStore.StoredCover cover = store.get(id).orElseThrow(() -> new CoverNotFoundException(id));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(cover.info().contentType()))
                .body(cover.bytes());
    }
}
