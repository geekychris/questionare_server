package com.example.questionnaire.export;

import com.example.questionnaire.model.Campaign;
import com.example.questionnaire.model.Question;
import com.example.questionnaire.model.QuestionType;
import com.example.questionnaire.model.Survey;
import com.example.questionnaire.model.SurveyVersion;
import com.example.questionnaire.model.UserResponse;
import com.example.questionnaire.model.CampaignRecipient;
import com.example.questionnaire.lists.RecipientListService;
import com.example.questionnaire.repository.CampaignRecipientRepository;
import com.example.questionnaire.repository.UserResponseRepository;
import com.example.questionnaire.security.CurrentUser;
import com.example.questionnaire.service.CampaignService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Pull-based feed of a campaign's responses for warehouses and labeling tools: wide rows (one per
 * submission, columns named by machine name), long rows (one per answer) and LabelHive tasks.
 * Paging is by cursor: the id of the submission's first stored row, so {@code after=<cursor>}
 * returns only newer submissions.
 */
@Service
public class ExportService {

    public static final int DEFAULT_LIMIT = 1000;
    public static final int MAX_LIMIT = 10000;
    public static final List<String> FIXED = List.of("submission_id", "campaign_id", "survey_id", "survey_version", "submitted_at", "respondent");

    private final CampaignService campaigns;
    private final UserResponseRepository responses;
    private final ObjectMapper json;
    private final CampaignRecipientRepository recipients;
    private final com.example.questionnaire.repository.CampaignRepository campaignRepository;

    public ExportService(CampaignService campaigns, UserResponseRepository responses, ObjectMapper json,
                         CampaignRecipientRepository recipients, com.example.questionnaire.repository.CampaignRepository campaignRepository) {
        this.campaignRepository = campaignRepository;
        this.campaigns = campaigns;
        this.responses = responses;
        this.json = json;
        this.recipients = recipients;
    }

    /** One page: the submissions, their cursors, and the next cursor (null when there is no more). */
    public record Page(Campaign campaign, List<Sub> submissions, Long nextCursor, List<String> columns) {
    }

    /**
     * {@code extra}: edited_at (campaigns that allow edits) and attr_* (campaigns that carry attributes),
     * appended after the answer columns. {@code attributes}: the recipient's attributes, only when carried.
     */
    public record Sub(long cursor, String submissionId, int surveyVersion, String submittedAt, String respondent,
                      Map<String, Object> answers, List<UserResponse> rows, Map<String, Object> extra,
                      Map<String, String> attributes) {
        public Sub(long cursor, String submissionId, int surveyVersion, String submittedAt, String respondent,
                   Map<String, Object> answers, List<UserResponse> rows) {
            this(cursor, submissionId, surveyVersion, submittedAt, respondent, answers, rows, Map.of(), Map.of());
        }
    }

    @Transactional(readOnly = true)
    public Page page(Long campaignId, long after, int limit, CurrentUser user) {
        Campaign c = campaigns.load(campaignId, user);
        int lim = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        List<String> ids = responses.submissionIdsAfter(c.getId(), after, PageRequest.of(0, lim));
        List<Sub> subs = new ArrayList<>();
        if (!ids.isEmpty()) {
            Map<String, List<UserResponse>> bySub = new LinkedHashMap<>();
            ids.forEach(i -> bySub.put(i, new ArrayList<>()));
            for (UserResponse r : responses.findBySubmissionIdInOrderById(ids)) {
                bySub.get(r.getSubmissionId()).add(r);
            }
            Map<Long, CampaignRecipient> byRecipient = new java.util.HashMap<>();
            if (c.isCarryAttributes()) {
                recipients.findByCampaignIdOrderById(c.getId()).forEach(r -> byRecipient.put(r.getId(), r));
            }
            List<String> attrKeys = attributeKeys(c);
            for (var e : bySub.entrySet()) {
                List<UserResponse> rows = e.getValue();
                UserResponse first = rows.get(0);
                // A personal-link answer is identified by a pseudonym (r-<id>), never by email or name.
                String respondent = first.getRecipientId() != null ? "r-" + first.getRecipientId()
                        : c.isRequireLogin() ? first.getUserId() : null;
                Map<String, Object> extra = new LinkedHashMap<>();
                Map<String, String> attrs = Map.of();
                if (c.isAllowEdit()) {
                    LocalDateTime edited = rows.stream().map(UserResponse::getUpdatedAt).filter(java.util.Objects::nonNull)
                            .max(java.util.Comparator.naturalOrder()).orElse(null);
                    extra.put("edited_at", edited == null ? null : edited.atZone(ZoneId.systemDefault()).toOffsetDateTime().toString());
                }
                if (c.isCarryAttributes()) {
                    CampaignRecipient r = first.getRecipientId() == null ? null : byRecipient.get(first.getRecipientId());
                    attrs = r == null ? Map.of() : RecipientListService.readAttrs(r.getAttributes());
                    for (String k : attrKeys) {
                        extra.put("attr_" + k, attrs.get(k));
                    }
                }
                subs.add(new Sub(first.getId(), e.getKey(), first.getSurveyVersion() == null ? 0 : first.getSurveyVersion().getVersionNo(),
                        first.getSubmissionDate().atZone(ZoneId.systemDefault()).toOffsetDateTime().toString(), respondent,
                        SubmissionAnswers.byName(rows), rows, extra, attrs));
            }
        }
        Long next = subs.size() == lim ? subs.get(subs.size() - 1).cursor() : null;
        List<String> cols = new ArrayList<>(columns(c.getSurveyVersion().getSurvey()));
        cols.addAll(extraColumns(c));
        return new Page(c, subs, next, cols);
    }

    /** The union of the campaign's recipients' attribute keys, sorted, so the columns stay the same from page to page. */
    private List<String> attributeKeys(Campaign c) {
        if (!c.isCarryAttributes()) return List.of();
        java.util.TreeSet<String> keys = new java.util.TreeSet<>();
        recipients.findByCampaignIdOrderById(c.getId()).forEach(r -> keys.addAll(RecipientListService.readAttrs(r.getAttributes()).keySet()));
        return new ArrayList<>(keys);
    }

    /** Columns appended after the answers: edited_at when edits are allowed, attr_<key> when attributes are carried. */
    public List<String> extraColumns(Campaign c) {
        List<String> out = new ArrayList<>();
        if (c.isAllowEdit()) out.add("edited_at");
        attributeKeys(c).forEach(k -> out.add("attr_" + k));
        return out;
    }

    /** Renders one page in the given format to the writer {@code open} returns (called with the next cursor). */
    @Transactional(readOnly = true)
    public void write(Long campaignId, long after, int limit, String format, String shape, String field, CurrentUser user,
                      java.util.function.Function<Long, java.io.PrintWriter> open) {
        Page page = page(campaignId, after, limit, user);
        java.io.PrintWriter out = open.apply(page.nextCursor());
        if (format.equals("labelhive")) {
            for (Sub s : page.submissions()) {
                for (Map<String, Object> task : labelTasks(page, s, field)) {
                    out.print(toJson(task));
                    out.print('\n');
                }
            }
        } else if (format.equals("csv") && shape.equals("wide")) {
            List<String> cols = columnsFor(page);
            out.print(joinCsv(cols));
            out.print("\r\n");
            for (Sub s : page.submissions()) {
                Map<String, Object> row = wideRow(page, s);
                out.print(joinCsv(cols.stream().map(c -> cell(row.get(c))).toList()));
                out.print("\r\n");
            }
        } else if (format.equals("csv")) {
            List<String> cols = new ArrayList<>(List.of("submission_id", "campaign_id", "survey_id", "survey_version", "submitted_at",
                    "respondent", "question", "type", "value", "other_text"));
            cols.addAll(extraColumns(page.campaign()));
            out.print(joinCsv(cols));
            out.print("\r\n");
            for (Sub s : page.submissions()) {
                for (Map<String, Object> row : longRows(page, s)) {
                    out.print(joinCsv(cols.stream().map(c -> cell(row.get(c))).toList()));
                    out.print("\r\n");
                }
            }
        } else {
            for (Sub s : page.submissions()) {
                if (shape.equals("wide")) {
                    out.print(toJson(wideRow(page, s)));
                    out.print('\n');
                } else {
                    for (Map<String, Object> row : longRows(page, s)) {
                        out.print(toJson(row));
                        out.print('\n');
                    }
                }
            }
        }
        out.flush();
    }

    /** Column names for the survey: fixed columns, then machine names in first-seen order (+ _other for other questions). */
    public static List<String> columns(Survey s) {
        List<String> cols = new ArrayList<>(FIXED);
        Set<String> seen = new LinkedHashSet<>();
        for (SurveyVersion v : s.getVersions()) {
            if (!v.isPublished()) {
                continue;
            }
            for (Question q : v.questions()) {
                if (seen.add(q.getMachineName())) {
                    cols.add(q.getMachineName());
                    if (q.questionType() == QuestionType.OTHER) {
                        cols.add(q.getMachineName() + "_other");
                    }
                }
            }
        }
        return cols;
    }

    public Map<String, Object> wideRow(Page p, Sub s) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("submission_id", s.submissionId());
        row.put("campaign_id", p.campaign().getId());
        row.put("survey_id", p.campaign().getSurveyVersion().getSurvey().getId());
        row.put("survey_version", s.surveyVersion());
        row.put("submitted_at", s.submittedAt());
        row.put("respondent", s.respondent());
        row.putAll(s.answers());
        row.putAll(s.extra());
        return row;
    }

    public List<Map<String, Object>> longRows(Page p, Sub s) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (UserResponse r : s.rows()) {
            Question q = r.getQuestion();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("submission_id", s.submissionId());
            row.put("campaign_id", p.campaign().getId());
            row.put("survey_id", p.campaign().getSurveyVersion().getSurvey().getId());
            row.put("survey_version", s.surveyVersion());
            row.put("submitted_at", s.submittedAt());
            row.put("respondent", s.respondent());
            row.put("question", q.getMachineName());
            row.put("type", q.getType());
            Object value;
            if (r.getSelectedOption() != null) {
                value = r.getSelectedOption().getValueCode();
            } else if (r.getNumericResponse() != null) {
                value = r.getNumericResponse() == Math.rint(r.getNumericResponse()) ? (Object) r.getNumericResponse().longValue() : r.getNumericResponse();
            } else {
                value = r.getTextResponse();
            }
            row.put("value", value);
            row.put("other_text", r.getSelectedOption() != null ? r.getTextResponse() : null);
            row.putAll(s.extra());
            out.add(row);
        }
        return out;
    }

    /** LabelHive tasks: one per text-type answer (or only the question named by {@code field}). */
    public List<Map<String, Object>> labelTasks(Page p, Sub s, String field) {
        Campaign c = p.campaign();
        Survey survey = c.getSurveyVersion().getSurvey();
        List<Map<String, Object>> out = new ArrayList<>();
        for (UserResponse r : s.rows()) {
            Question q = r.getQuestion();
            boolean text = q.questionType() != null && q.questionType().isText();
            if (field != null && !field.isBlank() ? !field.equals(q.getMachineName()) : !text) {
                continue;
            }
            String t = r.getTextResponse();
            if (t == null || t.isBlank()) {
                continue;
            }
            out.add(LabelHiveTaskFormatter.task(c.getId(), c.getName(), survey.getId(), survey.getKey(), s.surveyVersion(),
                    s.submissionId(), q.getMachineName(), q.getText(), t, s.submittedAt(),
                    c.isCarryAttributes() ? s.attributes() : null));
        }
        return out;
    }

    // ---- schema

    public record Column(String name, String qid, String type, String text, int firstSeenVersion, int lastSeenVersion,
                         List<String> values) {
    }

    /** The column dictionary: union across published versions, keyed by machine name. */
    @Transactional(readOnly = true)
    public Map<String, Object> schema(Long surveyId, CurrentUser user, com.example.questionnaire.survey.SurveyService surveys) {
        Survey s = surveys.load(surveyId, user);
        Map<String, Column> cols = new LinkedHashMap<>();
        for (SurveyVersion v : s.getVersions()) {
            if (!v.isPublished()) {
                continue;
            }
            for (Question q : v.questions()) {
                List<String> values = q.getOptions().stream().map(o -> o.getValueCode()).toList();
                Column old = cols.get(q.getMachineName());
                cols.put(q.getMachineName(), new Column(q.getMachineName(), q.getQid(), q.getType(), q.getText(),
                        old == null ? v.getVersionNo() : old.firstSeenVersion(), v.getVersionNo(), values));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("surveyId", s.getId());
        out.put("key", s.getKey());
        out.put("fixedColumns", FIXED);
        // Columns campaigns of this survey add when they allow edits or carry recipient attributes.
        java.util.LinkedHashSet<String> extra = new java.util.LinkedHashSet<>();
        for (Campaign c : campaignsOf(s)) {
            extraColumns(c).forEach(extra::add);
        }
        out.put("extraColumns", new ArrayList<>(extra));
        out.put("columns", new ArrayList<>(cols.values()));
        Map<String, Object> props = new TreeMap<>();
        props.put("submission_id", Map.of("type", "string"));
        props.put("campaign_id", Map.of("type", "integer"));
        props.put("survey_id", Map.of("type", "integer"));
        props.put("survey_version", Map.of("type", "integer"));
        props.put("submitted_at", Map.of("type", "string", "format", "date-time"));
        props.put("respondent", Map.of("type", List.of("string", "null")));
        for (String k : extra) {
            props.put(k, Map.of("type", List.of("string", "null")));
        }
        for (Column c : cols.values()) {
            props.put(c.name(), jsonType(c));
            if ("OTHER".equals(c.type())) {
                props.put(c.name() + "_other", Map.of("type", List.of("string", "null")));
            }
        }
        out.put("jsonSchema", Map.of("$schema", "https://json-schema.org/draft/2020-12/schema", "type", "object", "properties", props));
        return out;
    }

    private List<Campaign> campaignsOf(Survey s) {
        return campaignRepository.findBySurveyVersion_Survey_Id(s.getId());
    }

    private static Map<String, Object> jsonType(Column c) {
        QuestionType t = QuestionType.parse(c.type());
        if (t == null) {
            return Map.of();
        }
        return switch (t) {
            case RATING, NPS -> Map.of("type", List.of("integer", "null"));
            case MULTIPLE_CHOICE -> Map.of("type", List.of("array", "null"), "items", Map.of("type", "string", "enum", c.values()));
            case SINGLE_CHOICE, OTHER -> Map.of("type", List.of("string", "null"), "enum", withNull(c.values()));
            case YES_NO -> Map.of("type", List.of("string", "null"), "enum", withNull(List.of("yes", "no")));
            case DATE -> Map.of("type", List.of("string", "null"), "format", "date");
            default -> Map.of("type", List.of("string", "null"));
        };
    }

    private static List<Object> withNull(List<String> values) {
        List<Object> l = new ArrayList<>(values);
        l.add(null);
        return l;
    }

    public String toJson(Object o) {
        try {
            return json.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Value as one CSV cell: scalars as text, lists as a JSON array. */
    public String cell(Object v) {
        if (v == null) {
            return "";
        }
        if (v instanceof List<?>) {
            return toJson(v);
        }
        String s = String.valueOf(v);
        return s;
    }

    static ResponseStatusException bad(String m) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, m);
    }

    /** Columns used by a page: the survey's, plus any name seen in answers but unknown (defensive). */
    public List<String> columnsFor(Page p) {
        List<String> cols = new ArrayList<>(p.columns());
        Set<String> have = new LinkedHashSet<>(cols);
        for (Sub s : p.submissions()) {
            for (String k : s.answers().keySet()) {
                if (have.add(k)) {
                    cols.add(k);
                }
            }
        }
        return cols;
    }

    public static String joinCsv(List<String> cells) {
        return cells.stream().map(ExportService::csv).collect(Collectors.joining(","));
    }

    /** RFC 4180 quoting; also defuses spreadsheet formulas by prefixing a quote to cells starting with = + - @ tab or CR. */
    static String csv(String s) {
        String v = s == null ? "" : s;
        if (!v.isEmpty() && "=+-@\t\r".indexOf(v.charAt(0)) >= 0 && !v.matches("-?[0-9.]+")) {
            v = "'" + v;
        }
        if (v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r")) {
            return "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }
}
