package com.example.questionnaire.controller;

import com.example.questionnaire.lists.RecipientListService;
import com.example.questionnaire.lists.RecipientListService.Detail;
import com.example.questionnaire.lists.RecipientListService.Member;
import com.example.questionnaire.lists.RecipientListService.Summary;
import com.example.questionnaire.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Recipient lists API (roles admin/creator; a creator only their own). Members are given as
 * strings ({@code "sam@example.com"} or {@code "Sam <sam@example.com>"}) or objects
 * {@code {email, name}}. State-changing calls need the CSRF token, or an API token.
 */
@RestController
@RequestMapping("/api/recipient-lists")
public class RecipientListController {

    private final RecipientListService lists;

    public RecipientListController(RecipientListService lists) {
        this.lists = lists;
    }

    public record ListRequest(String name, List<Object> members) { }

    public record MembersRequest(List<Object> members) { }

    @GetMapping
    public List<Summary> all(Authentication auth) {
        return lists.list(CurrentUser.from(auth));
    }

    @PostMapping
    public Detail create(@RequestBody ListRequest req, Authentication auth) {
        return lists.create(req.name(), members(req.members()), CurrentUser.from(auth));
    }

    @GetMapping("/{id}")
    public Detail get(@PathVariable Long id, Authentication auth) {
        return lists.get(id, CurrentUser.from(auth));
    }

    /** Renames and/or replaces the members (an omitted field is unchanged). */
    @PutMapping("/{id}")
    public Detail update(@PathVariable Long id, @RequestBody ListRequest req, Authentication auth) {
        return lists.update(id, req.name(), req.members() == null ? null : members(req.members()), CurrentUser.from(auth));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id, Authentication auth) {
        lists.delete(id, CurrentUser.from(auth));
        return ResponseEntity.noContent().build();
    }

    /**
     * Creates a list from CSV (header: name,email plus any attribute columns). The body is the CSV
     * ({@code text/csv} or text/plain, with {@code ?name=}), or a multipart upload with a {@code file}
     * part and a {@code name} field. Answers {list, imported, duplicates, errors[]}; bad rows are
     * listed, the rest imported.
     */
    @PostMapping(value = "/import", consumes = {"text/csv", "text/plain"})
    public RecipientListService.Imported importCsv(@RequestParam String name, @RequestBody String csv, Authentication auth) {
        return lists.importCsv(name, limited(csv), CurrentUser.from(auth));
    }

    @PostMapping(value = "/import", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    public RecipientListService.Imported importUpload(@RequestParam String name, @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
                                                      Authentication auth) throws java.io.IOException {
        return lists.importCsv(name, limited(new String(file.getBytes(), java.nio.charset.StandardCharsets.UTF_8)), CurrentUser.from(auth));
    }

    @GetMapping(value = "/{id}/export.csv", produces = "text/csv")
    public ResponseEntity<String> exportCsv(@PathVariable Long id, Authentication auth) {
        return ResponseEntity.ok().contentType(new org.springframework.http.MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8))
                .cacheControl(org.springframework.http.CacheControl.noStore())
                .header("Content-Disposition", "attachment; filename=\"recipient-list-" + id + ".csv\"")
                .body(lists.exportCsv(id, CurrentUser.from(auth)));
    }

    private static String limited(String csv) {
        if (csv != null && csv.length() > 2_000_000) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "the CSV is larger than 2 MB");
        }
        return csv;
    }

    @PostMapping("/{id}/members")
    public Detail add(@PathVariable Long id, @RequestBody MembersRequest req, Authentication auth) {
        return lists.addMembers(id, members(req.members()), CurrentUser.from(auth));
    }

    @DeleteMapping("/{id}/members")
    public Detail remove(@PathVariable Long id, @RequestBody MembersRequest req, Authentication auth) {
        return lists.removeMembers(id, members(req.members()).stream().map(Member::email).toList(), CurrentUser.from(auth));
    }

    static List<Member> members(List<Object> raw) {
        List<Member> out = new ArrayList<>();
        if (raw == null) return out;
        for (Object o : raw) {
            if (o instanceof String s) {
                out.addAll(RecipientListService.parse(s));
            } else if (o instanceof Map<?, ?> m) {
                Object email = m.get("email");
                Object name = m.get("name");
                Map<String, String> attrs = null;
                if (m.get("attributes") instanceof Map<?, ?> a) {
                    attrs = new java.util.LinkedHashMap<>();
                    for (var e : a.entrySet()) {
                        attrs.put(String.valueOf(e.getKey()), e.getValue() == null ? "" : String.valueOf(e.getValue()));
                    }
                } else if (m.get("attributes") != null) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "attributes is an object of text values");
                }
                out.add(new Member(email == null ? null : String.valueOf(email), name == null ? null : String.valueOf(name), attrs));
            } else if (o != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "members are strings or {email, name}");
            }
        }
        return out;
    }
}
