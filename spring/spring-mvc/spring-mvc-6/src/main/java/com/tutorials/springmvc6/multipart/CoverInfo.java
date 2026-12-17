package com.tutorials.springmvc6.multipart;

/**
 * What the API answers after an upload (never the image bytes themselves).
 *
 * @param bookId      the book the cover belongs to
 * @param altText     text alternative
 * @param credit      optional credit
 * @param contentType image media type
 * @param size        image size in bytes
 * @author Animesh Kumar Dubey
 */
public record CoverInfo(long bookId, String altText, String credit, String contentType, long size) {
}
