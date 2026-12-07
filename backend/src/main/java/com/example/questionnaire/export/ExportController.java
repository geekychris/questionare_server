package com.example.questionnaire.export;

import com.example.questionnaire.security.CurrentUser;
import com.example.questionnaire.survey.SurveyService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Response feeds (roles admin/creator; owner or admin of the campaign). Poll with {@code after=} set
 * to the previous page's {@code X-Next-Cursor} header to load incrementally. See docs/EXPORT.md.
 */
@RestController
public class ExportController {

    private final ExportService export;
    private final SurveyService surveys;

    public ExportController(ExportService export, SurveyService surveys) {
        this.export = export;
        this.surveys = surveys;
    }

    /**
     * @param format csv (default), jsonl, or labelhive
     * @param shape  wide (one row per submission, default) or long (one row per answer); csv and jsonl only
     * @param field  labelhive only: the machine name of the question to label (default: every text question)
     */
    @GetMapping("/api/campaigns/{id}/export")
    public void export(@PathVariable Long id,
                       @RequestParam(defaultValue = "csv") String format,
                       @RequestParam(defaultValue = "wide") String shape,
                       @RequestParam(defaultValue = "0") long after,
                       @RequestParam(defaultValue = "0") int limit,
                       @RequestParam(required = false) String field,
                       Authentication auth, HttpServletResponse response) throws IOException {
        if (!List.of("csv", "jsonl", "labelhive").contains(format)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "format must be csv, jsonl or labelhive");
        }
        if (!List.of("wide", "long").contains(shape)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "shape must be wide or long");
        }
        boolean csv = format.equals("csv");
        // Rendering happens inside the service's transaction (lazy entities); the headers are set when
        // the page is known, before the first byte is written.
        export.write(id, Math.max(0, after), limit, format, shape, field, CurrentUser.from(auth), next -> {
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setContentType(csv ? "text/csv" : MediaType.APPLICATION_NDJSON_VALUE);
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("X-Next-Cursor", next == null ? "" : String.valueOf(next));
            response.setHeader("Content-Disposition", "inline; filename=\"campaign-" + id + "." + (csv ? "csv" : "jsonl") + "\"");
            try {
                return response.getWriter();
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    /** The column dictionary and JSON Schema for a survey's exports, across all published versions. */
    @GetMapping("/api/surveys/{id}/schema")
    public Map<String, Object> schema(@PathVariable Long id, Authentication auth) {
        return export.schema(id, CurrentUser.from(auth), surveys);
    }
}
