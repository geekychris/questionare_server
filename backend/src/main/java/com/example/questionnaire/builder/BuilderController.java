package com.example.questionnaire.builder;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * The survey builder: one static page and its ES modules (resources/builder/). Served for signed-in
 * admins and creators only (SecurityConfig); the page talks to {@code /api/surveys} with the
 * session's CSRF token. The live preview reuses the respondent renderer under {@code /r/assets}.
 */
@RestController
public class BuilderController {

    private static final Map<String, MediaType> ASSETS = Map.of(
            "builder.js", MediaType.valueOf("text/javascript;charset=UTF-8"),
            "builderState.js", MediaType.valueOf("text/javascript;charset=UTF-8"),
            "dragReorder.js", MediaType.valueOf("text/javascript;charset=UTF-8"),
            "preview.js", MediaType.valueOf("text/javascript;charset=UTF-8"),
            "previewFrame.js", MediaType.valueOf("text/javascript;charset=UTF-8"),
            "previewFrame.html", MediaType.valueOf("text/html;charset=UTF-8"),
            "builder.css", MediaType.valueOf("text/css;charset=UTF-8"));

    @GetMapping(value = "/builder", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<byte[]> page() throws IOException {
        return ResponseEntity.ok().contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                .cacheControl(CacheControl.noStore())
                .header("Content-Security-Policy", "default-src 'self'; style-src 'self' 'unsafe-inline'; frame-ancestors 'self'; base-uri 'none'")
                .body(read("index.html"));
    }

    @GetMapping("/builder/assets/{file}")
    public ResponseEntity<byte[]> asset(@PathVariable String file) throws IOException {
        MediaType type = ASSETS.get(file);
        if (type == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok().contentType(type).cacheControl(CacheControl.noCache()).body(read(file));
    }

    private static byte[] read(String name) throws IOException {
        try (InputStream in = new ClassPathResource("builder/" + name).getInputStream()) {
            return in.readAllBytes();
        }
    }
}
