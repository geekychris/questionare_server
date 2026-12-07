package com.example.questionnaire.respondent;

import com.example.questionnaire.events.OutboxService;
import com.example.questionnaire.model.AnswerOption;
import com.example.questionnaire.model.Campaign;
import com.example.questionnaire.model.Question;
import com.example.questionnaire.model.QuestionType;
import com.example.questionnaire.model.Section;
import com.example.questionnaire.model.SurveyVersion;
import com.example.questionnaire.model.UserResponse;
import com.example.questionnaire.model.CampaignRecipient;
import com.example.questionnaire.model.RecipientToken;
import com.example.questionnaire.repository.CampaignRecipientRepository;
import com.example.questionnaire.repository.CampaignRepository;
import com.example.questionnaire.repository.RecipientTokenRepository;
import com.example.questionnaire.security.RecipientTokens;
import com.example.questionnaire.repository.UserResponseRepository;
import com.example.questionnaire.security.ShareTokens;
import com.example.questionnaire.survey.ShowIf;
import com.example.questionnaire.survey.ShowIfEvaluator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Share-link access for respondents (docs/RESPONDENTS.md). */
@Service
public class RespondentService {

    public static final int MAX_TEXT = 2000;
    public static final int MAX_OTHER = 500;

    private final CampaignRepository campaigns;
    private final UserResponseRepository responses;
    private final ObjectMapper json;
    private final CampaignRecipientRepository recipients;
    private final RecipientTokenRepository tokens;
    private final OutboxService events;

    public RespondentService(CampaignRepository campaigns, UserResponseRepository responses, ObjectMapper json,
                             CampaignRecipientRepository recipients, RecipientTokenRepository tokens, OutboxService events) {
        this.events = events;
        this.campaigns = campaigns;
        this.responses = responses;
        this.json = json;
        this.recipients = recipients;
        this.tokens = tokens;
    }

    /** The result of a stored submission. */
    public record Stored(Long campaignId, String submissionId) {
    }

    /** The campaign behind a token: 404 for an unknown token, 410 when it no longer accepts responses. */
    @Transactional(readOnly = true)
    public Campaign open(String token) {
        if (!ShareTokens.looksValid(token)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown survey link");
        }
        Campaign c = campaigns.findByShareToken(token)
                .filter(Campaign::isOpenLinkEnabled) // the anonymous link switched off answers as if unknown
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown survey link"));
        if (!c.isAcceptingResponses(LocalDateTime.now())) {
            throw new ResponseStatusException(HttpStatus.GONE, "This survey is closed");
        }
        return c;
    }

    @Transactional(readOnly = true)
    public RespondentForm form(String token) {
        return formFor(open(token));
    }

    /** The form of a campaign already opened (call inside a transaction: the sections load lazily). */
    public RespondentForm formFor(Campaign c) {
        SurveyVersion v = c.getSurveyVersion();
        List<RespondentForm.Section> sections = new ArrayList<>();
        for (Section s : v.getSections()) {
            if (s.getQuestions().isEmpty()) {
                continue;
            }
            sections.add(new RespondentForm.Section(s.getTitle(), s.getQuestions().stream().map(this::formQuestion).toList()));
        }
        return new RespondentForm(v.getTitle(), v.getIntro(), c.isRequireLogin(), sections);
    }

    private RespondentForm.Question formQuestion(Question q) {
        QuestionType t = q.questionType();
        List<RespondentForm.Option> opts = t != null && t.isChoice()
                ? q.getOptions().stream().map(o -> new RespondentForm.Option(o.getId(), o.getValueCode(), o.getText(),
                        o.isAllowOther() ? Boolean.TRUE : null)).toList()
                : null;
        return new RespondentForm.Question(q.getId(), q.getQid(), q.getText(), t == null ? q.getType() : t.name(),
                q.isRequired(), readShowIf(q), readConfig(q), opts);
    }

    private ShowIf readShowIf(Question q) {
        try {
            return q.getShowIf() == null ? null : json.readValue(q.getShowIf(), ShowIf.class);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private Map<String, Object> readConfig(Question q) {
        try {
            return q.getConfig() == null ? null : json.readValue(q.getConfig(), new TypeReference<Map<String, Object>>() {});
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    @Transactional(readOnly = true)
    public boolean alreadyAnswered(Campaign c, String respondentId) {
        return responses.existsByUserIdAndCampaign_Id(respondentId, c.getId());
    }

    /** Validates and stores one submission under {@code respondentId}; all its rows share one submission id. */
    @Transactional
    public Stored submit(String token, Submission submission, String respondentId) {
        Campaign c = open(token);
        String submissionId = UUID.randomUUID().toString();
        List<UserResponse> all = validate(c, submission, respondentId, null, submissionId, LocalDateTime.now());
        if (alreadyAnswered(c, respondentId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "already answered");
        }
        responses.saveAll(all);
        // Same transaction as the answers: a stored response always has its event (SURVEY-4).
        events.record(c, submissionId, all, respondentId, null, false);
        return new Stored(c.getId(), submissionId);
    }

    /** Parses and checks the answers against the campaign's survey version; returns the rows to store. */
    private List<UserResponse> validate(Campaign c, Submission submission, String respondentId, Long recipientId,
                                        String submissionId, LocalDateTime now) {
        if (submission == null || submission.answers() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "answers are required");
        }
        SurveyVersion version = c.getSurveyVersion();
        List<Question> questions = version.questions();
        Map<Long, Question> byId = new HashMap<>();
        questions.forEach(q -> byId.put(q.getId(), q));
        if (submission.answers().size() > byId.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "too many answers");
        }

        // Parse every answer into its rows (and the value show-if rules see), per question.
        Map<Long, List<UserResponse>> rowsByQuestion = new LinkedHashMap<>();
        Map<String, Object> values = new HashMap<>();
        Set<Long> seen = new HashSet<>();
        for (Submission.Answer a : submission.answers()) {
            Question q = a == null ? null : byId.get(a.questionId());
            if (q == null || !seen.add(q.getId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown or repeated question");
            }
            List<UserResponse> rows = new ArrayList<>();
            Object value = parse(q, a, rows);
            if (rows.isEmpty()) {
                continue; // left blank
            }
            for (UserResponse r : rows) {
                r.setQuestion(q);
                r.setUserId(respondentId);
                r.setRecipientId(recipientId);
                r.setSubmissionDate(now);
                r.setSubmissionId(submissionId);
                r.setCampaign(c);
                r.setSurveyVersion(version);
            }
            rowsByQuestion.put(q.getId(), rows);
            values.put(q.getQid(), value);
        }

        // Which questions this respondent could see; answers to hidden ones are refused, hidden ones are not required.
        List<ShowIfEvaluator.Node> nodes = questions.stream()
                .map(q -> new ShowIfEvaluator.Node(q.getQid(), q.questionType(), readShowIf(q))).toList();
        Set<String> visible = ShowIfEvaluator.visible(nodes, values);
        List<UserResponse> all = new ArrayList<>();
        for (Question q : questions) {
            boolean answered = rowsByQuestion.containsKey(q.getId());
            if (!visible.contains(q.getQid())) {
                if (answered) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "question \"" + q.getText() + "\" is not shown for these answers");
                }
                continue;
            }
            if (q.isRequired() && !answered) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "question \"" + q.getText() + "\" is required");
            }
            if (answered) {
                all.addAll(rowsByQuestion.get(q.getId()));
            }
        }
        if (all.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "no answers");
        }
        return all;
    }

    // ---- personal links (/r/k/{token})

    /** A recipient and the campaign their link belongs to. */
    public record Personal(CampaignRecipient recipient, Campaign campaign) { }

    /** What the page needs: the form, the saved draft or earlier answers, and the rules. */
    public record PersonalView(RespondentForm form, String draftJson, List<Submission.Answer> submittedAnswers,
                               boolean submitted, boolean allowEdit, LocalDateTime closesAt) { }

    /** The outcome of a personal submit; {@code first} is false for an edit. */
    public record PersonalStored(Long campaignId, String submissionId, boolean first) { }

    /** Finds the recipient behind a personal link: 404 for a malformed or unknown token, 410 once the campaign no longer accepts answers. */
    @Transactional(readOnly = true)
    public Personal openPersonal(String token) {
        if (!RecipientTokens.looksValid(token)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown survey link");
        }
        CampaignRecipient r = tokens.findByTokenHashAndPurpose(RecipientTokens.hash(token), RecipientToken.Purpose.SURVEY)
                .flatMap(t -> recipients.findById(t.getRecipientId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown survey link"));
        Campaign c = campaigns.findById(r.getCampaignId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown survey link"));
        if (!c.isAcceptingResponses(LocalDateTime.now())) {
            throw new ResponseStatusException(HttpStatus.GONE, "This survey is closed");
        }
        return new Personal(r, c);
    }

    /** The survey's title for the page shell. */
    @Transactional(readOnly = true)
    public String personalTitle(String token) {
        return openPersonal(token).campaign().getSurveyVersion().getTitle();
    }

    /** The page's data; opening the form marks an invited recipient as started. */
    @Transactional
    public PersonalView personalView(String token) {
        Personal p = openPersonal(token);
        CampaignRecipient r = recipients.findById(p.recipient().getId()).orElseThrow();
        if (r.getStatus() == CampaignRecipient.Status.INVITED || r.getStatus() == CampaignRecipient.Status.PENDING) {
            r.setStatus(CampaignRecipient.Status.STARTED);
            recipients.save(r);
        }
        boolean submitted = r.getSubmissionId() != null;
        List<Submission.Answer> answers = submitted ? answersOf(r.getSubmissionId()) : null;
        return new PersonalView(formFor(p.campaign()), r.getDraftJson(), answers, submitted,
                p.campaign().isAllowEdit(), p.campaign().getEndDate());
    }

    /** Saves the partial answers (shape and size only); refused once answered unless edits are allowed. */
    @Transactional
    public void saveDraft(String token, Submission draft) {
        Personal p = openPersonal(token);
        CampaignRecipient r = recipients.findLockedById(p.recipient().getId()).orElseThrow();
        if (r.getSubmissionId() != null && !p.campaign().isAllowEdit()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "already answered");
        }
        if (draft == null || draft.answers() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "answers are required");
        }
        Set<Long> ids = new HashSet<>();
        p.campaign().getSurveyVersion().questions().forEach(q -> ids.add(q.getId()));
        for (Submission.Answer a : draft.answers()) {
            if (a == null || a.questionId() == null || !ids.contains(a.questionId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown question in draft");
            }
        }
        String text;
        try {
            text = json.writeValueAsString(new Submission(draft.answers()));
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "malformed draft");
        }
        if (text.length() > CampaignRecipient.MAX_DRAFT) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "draft too large");
        }
        r.setDraftJson(text);
        r.setDraftSavedAt(LocalDateTime.now());
        if (r.getStatus() == CampaignRecipient.Status.INVITED || r.getStatus() == CampaignRecipient.Status.PENDING) {
            r.setStatus(CampaignRecipient.Status.STARTED);
        }
        recipients.save(r);
    }

    /** Stores the answers of a personal link: one submission per link; with allow-edit it is replaced in place. */
    @Transactional
    public PersonalStored submitPersonal(String token, Submission submission) {
        Personal p = openPersonal(token);
        Campaign c = p.campaign();
        CampaignRecipient r = recipients.findLockedById(p.recipient().getId()).orElseThrow();
        boolean edit = r.getSubmissionId() != null;
        if (edit && !c.isAllowEdit()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "already answered");
        }
        LocalDateTime now = LocalDateTime.now();
        String submissionId = edit ? r.getSubmissionId() : UUID.randomUUID().toString();
        List<UserResponse> all = validate(c, submission, "rcpt:" + r.getId(), r.getId(), submissionId, now);
        if (edit) {
            LocalDateTime first = responses.findBySubmissionId(submissionId).stream()
                    .map(UserResponse::getSubmissionDate).findFirst().orElse(now);
            responses.deleteBySubmissionId(submissionId);
            responses.flush();
            all.forEach(row -> {
                row.setSubmissionDate(first);
                row.setUpdatedAt(now);
            });
        }
        responses.saveAll(all);
        events.record(c, submissionId, all, "rcpt:" + r.getId(), r.getId(), edit);
        r.setStatus(CampaignRecipient.Status.RESPONDED);
        if (r.getRespondedAt() == null) r.setRespondedAt(now);
        r.setSubmissionId(submissionId);
        r.setDraftJson(null);
        r.setDraftSavedAt(null);
        recipients.save(r);
        return new PersonalStored(c.getId(), submissionId, !edit);
    }

    /** Rebuilds submission-shaped answers from stored rows, so an edit can start from what was sent. */
    private List<Submission.Answer> answersOf(String submissionId) {
        Map<Long, List<UserResponse>> byQuestion = new LinkedHashMap<>();
        for (UserResponse row : responses.findBySubmissionId(submissionId)) {
            byQuestion.computeIfAbsent(row.getQuestion().getId(), k -> new ArrayList<>()).add(row);
        }
        List<Submission.Answer> out = new ArrayList<>();
        for (var e : byQuestion.entrySet()) {
            List<UserResponse> rows = e.getValue();
            Question q = rows.get(0).getQuestion();
            QuestionType t = q.questionType();
            UserResponse first = rows.get(0);
            if (first.getSelectedOption() != null) {
                List<Long> ids = rows.stream().map(x -> x.getSelectedOption().getId()).toList();
                String other = rows.stream().map(UserResponse::getTextResponse).filter(java.util.Objects::nonNull).findFirst().orElse(null);
                out.add(t == QuestionType.MULTIPLE_CHOICE
                        ? new Submission.Answer(q.getId(), null, null, ids, null, other)
                        : new Submission.Answer(q.getId(), ids.get(0), null, null, null, other));
            } else if (first.getNumericResponse() != null) {
                out.add(new Submission.Answer(q.getId(), null, null, null, String.valueOf(first.getNumericResponse().longValue()), null));
            } else if (t == QuestionType.YES_NO || t == QuestionType.DATE) {
                out.add(new Submission.Answer(q.getId(), null, null, null, first.getTextResponse(), null));
            } else {
                out.add(new Submission.Answer(q.getId(), null, first.getTextResponse(), null, null, null));
            }
        }
        return out;
    }

    /** Validates one answer against its question; fills {@code rows}; returns the value for show-if (null = blank). */
    private static Object parse(Question q, Submission.Answer a, List<UserResponse> rows) {
        QuestionType t = q.questionType();
        if (t == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "question has an unknown type");
        }
        switch (t) {
            case SHORT_TEXT, LONG_TEXT -> {
                String text = a.text() == null ? "" : a.text().trim();
                if (text.length() > MAX_TEXT) {
                    throw bad("answer too long (max " + MAX_TEXT + ")");
                }
                if (!text.isEmpty()) {
                    UserResponse r = new UserResponse();
                    r.setTextResponse(text);
                    rows.add(r);
                    return text;
                }
                return null;
            }
            case YES_NO -> {
                String v = scalar(a);
                if (v.isEmpty()) {
                    return null;
                }
                v = v.toLowerCase();
                if (!v.equals("yes") && !v.equals("no")) {
                    throw bad("answer must be yes or no");
                }
                UserResponse r = new UserResponse();
                r.setTextResponse(v);
                rows.add(r);
                return v;
            }
            case DATE -> {
                String v = scalar(a);
                if (v.isEmpty()) {
                    return null;
                }
                try {
                    LocalDate.parse(v);
                } catch (DateTimeParseException e) {
                    throw bad("date must look like 2026-12-31");
                }
                UserResponse r = new UserResponse();
                r.setTextResponse(v);
                rows.add(r);
                return v;
            }
            case RATING, NPS -> {
                String v = scalar(a);
                if (v.isEmpty()) {
                    return null;
                }
                int n;
                try {
                    n = Integer.parseInt(v);
                } catch (NumberFormatException e) {
                    throw bad("answer must be a whole number");
                }
                int min = t == QuestionType.NPS ? 0 : 1;
                int max = t == QuestionType.NPS ? 10 : com.example.questionnaire.service.CampaignService.ratingMax(q);
                if (n < min || n > max) {
                    throw bad("answer must be between " + min + " and " + max);
                }
                UserResponse r = new UserResponse();
                r.setNumericResponse((double) n);
                rows.add(r);
                return n;
            }
            default -> {
                List<Long> ids = new ArrayList<>();
                if (a.optionIds() != null) {
                    ids.addAll(a.optionIds());
                }
                if (a.optionId() != null) {
                    ids.add(a.optionId());
                }
                ids = ids.stream().distinct().toList();
                if (ids.isEmpty()) {
                    return null;
                }
                if (t != QuestionType.MULTIPLE_CHOICE && ids.size() > 1) {
                    throw bad("only one option may be chosen");
                }
                List<String> codes = new ArrayList<>();
                for (Long id : ids) {
                    AnswerOption o = q.getOptions().stream().filter(x -> x.getId().equals(id)).findFirst()
                            .orElseThrow(() -> bad("unknown option"));
                    UserResponse r = new UserResponse();
                    r.setSelectedOption(o);
                    if (o.isAllowOther()) {
                        String other = a.otherText() != null ? a.otherText() : a.text();
                        other = other == null ? "" : other.trim();
                        if (other.isEmpty()) {
                            throw bad("please specify your answer for \"" + o.getText() + "\"");
                        }
                        if (other.length() > MAX_OTHER) {
                            throw bad("answer too long (max " + MAX_OTHER + ")");
                        }
                        r.setTextResponse(other);
                    }
                    rows.add(r);
                    codes.add(o.getValueCode());
                }
                return t == QuestionType.MULTIPLE_CHOICE ? codes : codes.get(0);
            }
        }
    }

    private static String scalar(Submission.Answer a) {
        String v = a.value() != null ? a.value() : a.text();
        return v == null ? "" : v.trim();
    }

    private static ResponseStatusException bad(String m) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, m);
    }

    /** A pre-parsed submission value helper for callers that need the stored rows of one submission. */
    @Transactional(readOnly = true)
    public List<UserResponse> rows(String submissionId) {
        return responses.findBySubmissionId(submissionId);
    }

    static boolean hasText(String s) {
        return StringUtils.hasText(s);
    }
}
