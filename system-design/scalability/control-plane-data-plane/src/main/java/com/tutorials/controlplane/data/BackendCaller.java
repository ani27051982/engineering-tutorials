package com.tutorials.controlplane.data;

import com.tutorials.controlplane.http.Http;
import java.io.IOException;

/**
 * Brings a signed call to one server of a backend.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface BackendCaller {

    /** Why a call failed, which decides what may be done next. */
    enum Why {
        /** There was no connection, so the backend has not seen the request. */
        NOT_SENT,
        /** The connection broke. The backend may have done the work. */
        BROKEN,
        /** There was no answer in time. The same doubt, and no time left. */
        TIMEOUT
    }

    /** A call without an answer. */
    final class Failed extends IOException {
        private static final long serialVersionUID = 1L;
        private final Why why;

        /**
         * Creates the failure.
         *
         * @param why  what is known about the call
         * @param text for the log
         */
        public Failed(Why why, String text) {
            super(text);
            this.why = why;
        }

        /** @return what is known about the call */
        public Why why() {
            return why;
        }
    }

    /**
     * Makes one attempt.
     *
     * @param address   {@code host:port}
     * @param call      the call
     * @param signature its signature
     * @param timeoutMs how long to wait for the answer
     * @return the answer of the backend, whatever its status
     * @throws Failed if there is none
     */
    Http.Reply call(String address, HopSigner.Call call, String signature, long timeoutMs) throws Failed;
}
