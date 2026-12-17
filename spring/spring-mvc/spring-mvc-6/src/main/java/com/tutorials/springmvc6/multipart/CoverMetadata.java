package com.tutorials.springmvc6.multipart;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * The JSON part of a cover upload.
 *
 * @param altText text alternative for screen readers (required)
 * @param credit  optional photographer / designer credit
 * @author Animesh Kumar Dubey
 */
public record CoverMetadata(@NotBlank @Size(max = 300) String altText, String credit) {
}
