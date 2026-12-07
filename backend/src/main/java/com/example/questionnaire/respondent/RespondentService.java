package com.example.questionnaire.respondent;

import com.example.questionnaire.model.AnswerOption;
import com.example.questionnaire.model.Campaign;
import com.example.questionnaire.model.Question;
import com.example.questionnaire.model.QuestionType;
import com.example.questionnaire.model.Section;
import com.example.questionnaire.model.SurveyVersion;
import com.example.questionnaire.model.UserResponse;
import com.example.questionnaire.repository.CampaignRepository;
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

    public RespondentService(CampaignRepository campaigns, UserResponseRepository responses, ObjectMapper json) {
        this.campaigns = campaigns;
        this.responses = responses;
        this.json = json;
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
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown survey link"));
        if (!c.isAcceptingResponses(LocalDateTime.now())) {
            throw new ResponseStatusException(HttpStatus.GONE, "This survey is closed");
        }
        return c;
    }

    @Transactional(readOnly = true)
    public RespondentForm form(String token) {
        Campaign c = open(token);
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
        String submissionId = UUID.randomUUID().toString();
        LocalDateTime now = LocalDateTime.now();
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
        if (alreadyAnswered(c, respondentId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "already answered");
        }
        responses.saveAll(all);
        return new Stored(c.getId(), submissionId);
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
