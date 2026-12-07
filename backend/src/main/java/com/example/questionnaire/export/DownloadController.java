package com.example.questionnaire.export;

import com.example.questionnaire.events.ResponseEventFactory;
import com.example.questionnaire.model.Campaign;
import com.example.questionnaire.model.Question;
import com.example.questionnaire.model.QuestionType;
import com.example.questionnaire.model.SurveyVersion;
import com.example.questionnaire.security.CurrentUser;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The whole campaign as one file (SURVEY-4): CSV or Parquet, wide or long, as an attachment. It walks the
 * same cursor pages as {@code /export} (same owner-or-admin check), one transaction per page, so memory
 * stays flat however many responses there are. {@code /export} itself is unchanged.
 */
@RestController
public class DownloadController {

    private final ExportService export;
    private final TransactionTemplate tx;
    private final int pageSize;

    public DownloadController(ExportService export, PlatformTransactionManager txm,
                              @Value("${app.export.download-page-size:1000}") int pageSize) {
        this.export = export;
        this.tx = new TransactionTemplate(txm);
        this.tx.setReadOnly(true);
        this.pageSize = Math.max(1, pageSize);
    }

    @GetMapping("/api/campaigns/{id}/download")
    public void download(@PathVariable Long id,
                         @RequestParam(defaultValue = "csv") String format,
                         @RequestParam(defaultValue = "wide") String shape,
                         Authentication auth, HttpServletResponse response) throws IOException {
        if (!List.of("csv", "parquet").contains(format)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "format must be csv or parquet");
        }
        if (!List.of("wide", "long").contains(shape)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "shape must be wide or long");
        }
        CurrentUser user = CurrentUser.from(auth);
        boolean wide = shape.equals("wide");
        boolean csv = format.equals("csv");
        DownloadWriter[] writer = new DownloadWriter[1];
        long cursor = 0;
        try {
            while (true) {
                final long after = cursor;
                Long next = tx.execute(status -> {
                    ExportService.Page page = export.page(id, after, pageSize, user);
                    try {
                        if (writer[0] == null) { // first page: access is checked, so the headers can go out
                            response.setCharacterEncoding("UTF-8");
                            response.setContentType(csv ? "text/csv" : "application/vnd.apache.parquet");
                            response.setHeader("Cache-Control", "no-store");
                            response.setHeader("Content-Disposition", "attachment; filename=\"campaign-" + id + "-" + shape + "." + format + "\"");
                            writer[0] = open(csv, wide, page, response);
                        }
                        for (ExportService.Sub s : page.submissions()) {
                            if (wide) {
                                writer[0].write(export.wideRow(page, s));
                            } else if (csv) {
                                for (Map<String, Object> r : export.longRows(page, s)) {
                                    writer[0].write(r);
                                }
                            } else {
                                for (Map<String, Object> r : answerRows(page, s)) {
                                    writer[0].write(r);
                                }
                            }
                        }
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                    return page.nextCursor();
                });
                if (next == null) {
                    break;
                }
                cursor = next;
            }
            writer[0].close();
            response.flushBuffer();
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private DownloadWriter open(boolean csv, boolean wide, ExportService.Page page, HttpServletResponse response) throws IOException {
        Campaign c = page.campaign();
        if (csv) {
            List<String> cols = wide ? wideColumns(page) : longCsvColumns(c);
            return new CsvDownloadWriter(response.getOutputStream(), cols, export);
        }
        List<ParquetDownloadWriter.Col> cols = new ArrayList<>();
        if (wide) {
            Map<String, QuestionType> types = questionTypes(c);
            for (String name : wideColumns(page)) {
                cols.add(switch (name) {
                    case "submission_id" -> new ParquetDownloadWriter.Col(name, ParquetDownloadWriter.Kind.STRING, true);
                    case "campaign_id", "survey_id" -> new ParquetDownloadWriter.Col(name, ParquetDownloadWriter.Kind.INT64, true);
                    case "survey_version" -> new ParquetDownloadWriter.Col(name, ParquetDownloadWriter.Kind.INT32, true);
                    default -> {
                        QuestionType t = types.get(name);
                        boolean number = t == QuestionType.RATING || t == QuestionType.NPS;
                        yield new ParquetDownloadWriter.Col(name, number ? ParquetDownloadWriter.Kind.INT64 : ParquetDownloadWriter.Kind.STRING, false);
                    }
                });
            }
        } else { // the same columns as the warehouse's answers table
            for (var col : com.example.questionnaire.warehouse.WarehouseTables.ANSWERS.columns()) {
                ParquetDownloadWriter.Kind k = switch (col.type()) {
                    case "bigint" -> ParquetDownloadWriter.Kind.INT64;
                    case "integer" -> ParquetDownloadWriter.Kind.INT32;
                    case "double" -> ParquetDownloadWriter.Kind.DOUBLE;
                    default -> ParquetDownloadWriter.Kind.STRING;
                };
                cols.add(new ParquetDownloadWriter.Col(col.name(), k, col.name().equals("response_id")));
            }
        }
        return new ParquetDownloadWriter(response.getOutputStream(), cols, export);
    }

    /** The long rows of a submission with the warehouse's answers columns (one row per picked option). */
    private List<Map<String, Object>> answerRows(ExportService.Page page, ExportService.Sub s) {
        List<Map<String, Object>> out = new ArrayList<>();
        long campaign = page.campaign().getId();
        long survey = page.campaign().getSurveyVersion().getSurvey().getId();
        for (Map<String, Object> a : ResponseEventFactory.answerRows(s.rows())) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("response_id", s.submissionId());
            r.put("campaign_id", campaign);
            r.put("survey_id", survey);
            r.put("survey_version", s.surveyVersion());
            r.put("question", a.get("question"));
            r.put("question_type", a.get("questionType"));
            r.put("value", a.get("value"));
            r.put("value_number", a.get("valueNumber"));
            r.put("value_choice", a.get("valueChoice"));
            out.add(r);
        }
        return out;
    }

    private static List<String> longCsvColumns(Campaign c) {
        List<String> cols = new ArrayList<>(List.of("submission_id", "campaign_id", "survey_id", "survey_version", "submitted_at",
                "respondent", "question", "type", "value", "other_text"));
        return cols;
    }

    /**
     * The wide file's columns, fixed for the whole file: the survey's (all published versions), the extras,
     * and an {@code _other} column for every choice question that has an "other" option.
     */
    private List<String> wideColumns(ExportService.Page page) {
        Set<String> cols = new LinkedHashSet<>(page.columns());
        for (SurveyVersion v : page.campaign().getSurveyVersion().getSurvey().getVersions()) {
            if (!v.isPublished()) {
                continue;
            }
            for (Question q : v.questions()) {
                if (q.getOptions().stream().anyMatch(o -> o.isAllowOther())) {
                    cols.add(q.getMachineName() + "_other");
                }
            }
        }
        return new ArrayList<>(cols);
    }

    private static Map<String, QuestionType> questionTypes(Campaign c) {
        Map<String, QuestionType> out = new LinkedHashMap<>();
        for (SurveyVersion v : c.getSurveyVersion().getSurvey().getVersions()) {
            if (v.isPublished()) {
                for (Question q : v.questions()) {
                    out.put(q.getMachineName(), q.questionType());
                }
            }
        }
        return out;
    }
}
