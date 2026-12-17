package com.tutorials.springmvc6.multipart;

import com.tutorials.springmvc6.problem.ProblemTypes;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * The uploaded file is not a PNG or JPEG image: 415 Unsupported Media Type, self-described like
 * {@link CoverNotFoundException}.
 *
 * @author Animesh Kumar Dubey
 */
public class UnsupportedCoverException extends ErrorResponseException {

    /**
     * @param contentType what the client sent
     */
    public UnsupportedCoverException(String contentType) {
        super(HttpStatus.UNSUPPORTED_MEDIA_TYPE, problem(contentType), null);
    }

    private static ProblemDetail problem(String contentType) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                "Covers must be image/png or image/jpeg, not " + contentType);
        problem.setType(ProblemTypes.UNSUPPORTED_COVER);
        problem.setTitle("Unsupported cover image");
        return problem;
    }
}
