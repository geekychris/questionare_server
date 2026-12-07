package com.example.questionnaire.lists;

import com.example.questionnaire.mail.MailException;
import com.example.questionnaire.mail.MailService;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Reads a recipient CSV: RFC 4180 quoting (commas and line breaks inside quotes, {@code ""}),
 * optional UTF-8 BOM, a header row with {@code email}, {@code name} and any further columns as
 * attributes (company, role, segment, ...). Without a header the columns are email[,name].
 * <p>
 * Bad rows are reported by line and skipped; the rest is imported. Duplicates (by lower-cased
 * email) keep the first row. Structural problems (bad attribute column names, too many attributes
 * or more than {@link RecipientListService#MAX_ENTRIES} rows) refuse the whole file.
 */
public final class CsvRecipientParser {

    public static final int MAX_ATTRIBUTES = 20;
    public static final int MAX_VALUE = 200;
    private static final Pattern KEY = Pattern.compile("[a-z0-9_]{1,40}");

    private CsvRecipientParser() {
    }

    public record RowError(int line, String value, String message) { }

    public record Result(List<RecipientListService.Member> members, int duplicates, List<RowError> errors,
                         List<String> attributeKeys) { }

    public static Result parse(String text) {
        List<List<String>> rows = rows(text == null ? "" : text);
        List<RowError> errors = new ArrayList<>();
        int emailCol = 0;
        int nameCol = 1;
        List<String> attrKeys = new ArrayList<>();
        Map<Integer, String> attrCols = new LinkedHashMap<>();
        int start = 0;
        if (!rows.isEmpty() && isHeader(rows.get(0))) {
            List<String> h = rows.get(0);
            emailCol = -1;
            nameCol = -1;
            for (int i = 0; i < h.size(); i++) {
                String key = h.get(i).trim().toLowerCase(Locale.ROOT).replaceAll("[\\s-]+", "_");
                if (key.equals("email") || key.equals("e_mail") || key.equals("email_address")) {
                    if (emailCol < 0) emailCol = i;
                } else if (key.equals("name") || key.equals("full_name")) {
                    if (nameCol < 0) nameCol = i;
                } else if (!key.isEmpty()) {
                    if (!KEY.matcher(key).matches()) {
                        throw bad("column \"" + abbreviate(h.get(i)) + "\" is not a valid attribute name (letters, digits and _, up to 40)");
                    }
                    if (attrKeys.contains(key)) {
                        throw bad("column \"" + key + "\" appears twice");
                    }
                    attrKeys.add(key);
                    attrCols.put(i, key);
                }
            }
            if (emailCol < 0) {
                throw bad("the header needs an \"email\" column");
            }
            if (attrKeys.size() > MAX_ATTRIBUTES) {
                throw bad("at most " + MAX_ATTRIBUTES + " attribute columns");
            }
            start = 1;
        }
        Map<String, RecipientListService.Member> seen = new LinkedHashMap<>();
        int dups = 0;
        for (int r = start; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            int line = r + 1;
            String email = cell(row, emailCol).trim();
            if (row.stream().allMatch(c -> c.isBlank())) continue;
            try {
                email = MailService.checkAddress(email);
            } catch (MailException e) {
                errors.add(new RowError(line, abbreviate(email), "not a plain email address"));
                continue;
            }
            Map<String, String> attrs = new LinkedHashMap<>();
            boolean ok = true;
            for (var e : attrCols.entrySet()) {
                String v = clean(cell(row, e.getKey()));
                if (v.length() > MAX_VALUE) {
                    errors.add(new RowError(line, email, "value of \"" + e.getValue() + "\" is longer than " + MAX_VALUE));
                    ok = false;
                    break;
                }
                if (!v.isEmpty()) attrs.put(e.getValue(), v);
            }
            if (!ok) continue;
            String name = nameCol >= 0 ? clean(cell(row, nameCol)) : "";
            String key = email.toLowerCase(Locale.ROOT);
            if (seen.containsKey(key)) {
                dups++;
                continue;
            }
            if (seen.size() >= RecipientListService.MAX_ENTRIES) {
                throw bad("a list holds at most " + RecipientListService.MAX_ENTRIES + " addresses");
            }
            seen.put(key, new RecipientListService.Member(email, name.isEmpty() ? null : name, attrs));
        }
        return new Result(new ArrayList<>(seen.values()), dups, errors, attrKeys);
    }

    private static boolean isHeader(List<String> first) {
        return first.stream().anyMatch(c -> {
            String k = c.trim().toLowerCase(Locale.ROOT);
            return k.equals("email") || k.equals("e-mail") || k.equals("email address") || k.equals("email_address");
        });
    }

    private static String cell(List<String> row, int i) {
        return i >= 0 && i < row.size() ? row.get(i) : "";
    }

    private static String clean(String s) {
        return s.replaceAll("[\\p{Cntrl}]+", " ").replaceAll("\\s+", " ").trim();
    }

    private static String abbreviate(String s) {
        String t = clean(s);
        return t.length() > 60 ? t.substring(0, 60) + "…" : t;
    }

    private static ResponseStatusException bad(String m) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, m);
    }

    /** RFC 4180 tokenizer; accepts CRLF, LF and CR line ends and drops a leading BOM. */
    static List<List<String>> rows(String text) {
        String s = text.startsWith("﻿") ? text.substring(1) : text;
        List<List<String>> out = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        boolean any = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < s.length() && s.charAt(i + 1) == '"') {
                        cur.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    cur.append(c);
                }
                continue;
            }
            switch (c) {
                case '"' -> {
                    quoted = true;
                    any = true;
                }
                case ',' -> {
                    row.add(cur.toString());
                    cur.setLength(0);
                    any = true;
                }
                case '\r', '\n' -> {
                    if (c == '\r' && i + 1 < s.length() && s.charAt(i + 1) == '\n') i++;
                    if (any || cur.length() > 0) {
                        row.add(cur.toString());
                        out.add(row);
                    }
                    row = new ArrayList<>();
                    cur.setLength(0);
                    any = false;
                }
                default -> {
                    cur.append(c);
                    any = true;
                }
            }
        }
        if (any || cur.length() > 0) {
            row.add(cur.toString());
            out.add(row);
        }
        return out;
    }
}
