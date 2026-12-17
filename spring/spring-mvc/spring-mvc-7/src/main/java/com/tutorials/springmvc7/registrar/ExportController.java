package com.tutorials.springmvc7.registrar;

import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/export} lists the formats; {@code GET /api/export/{format}} downloads the
 * catalogue. Unknown formats get a 404 problem.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
public class ExportController {

    private final ExportService exports;

    /**
     * @param exports the service registered by {@link ExportersRegistrar}
     */
    public ExportController(ExportService exports) {
        this.exports = exports;
    }

    /**
     * @return {"formats": [...]}
     */
    @GetMapping("/api/export")
    public Map<String, Object> formats() {
        return Map.of("formats", exports.formats());
    }

    /**
     * @param format format name
     * @return the document with the exporter's content type
     */
    @GetMapping("/api/export/{format}")
    public ResponseEntity<String> export(@PathVariable String format) {
        BookExporter exporter = exports.exporter(format)
                .orElseThrow(() -> new UnknownFormatException(format, exports.formats()));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(exporter.contentType() + ";charset=UTF-8"))
                .body(exports.export(exporter));
    }
}
