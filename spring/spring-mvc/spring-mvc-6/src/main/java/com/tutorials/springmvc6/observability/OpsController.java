package com.tutorials.springmvc6.observability;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * {@code /ops/requests}: shows what the observation handler recorded.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
public class OpsController {

    private final RecentRequests recentRequests;

    /**
     * @param recentRequests the handler bean from the root context
     */
    public OpsController(RecentRequests recentRequests) {
        this.recentRequests = recentRequests;
    }

    /**
     * The current request is not in the list: its observation stops after the response is written.
     *
     * @return recent requests, oldest first
     */
    @GetMapping("/ops/requests")
    public List<RequestRecord> recent() {
        return recentRequests.snapshot();
    }

    /**
     * @return 204 after clearing the history
     */
    @DeleteMapping("/ops/requests")
    public ResponseEntity<Void> clear() {
        recentRequests.clear();
        return ResponseEntity.noContent().build();
    }
}
