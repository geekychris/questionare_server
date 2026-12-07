package com.example.questionnaire.survey;

import com.example.questionnaire.model.AnswerOption;
import com.example.questionnaire.model.Question;
import com.example.questionnaire.model.QuestionType;
import com.example.questionnaire.model.Section;
import com.example.questionnaire.model.Survey;
import com.example.questionnaire.model.SurveyVersion;
import com.example.questionnaire.repository.CampaignRepository;
import com.example.questionnaire.repository.SurveyRepository;
import com.example.questionnaire.repository.UserResponseRepository;
import com.example.questionnaire.security.CurrentUser;
import com.example.questionnaire.survey.SurveyDocument.OptionDoc;
import com.example.questionnaire.survey.SurveyDocument.QuestionDoc;
import com.example.questionnaire.survey.SurveyDocument.SectionDoc;
import com.example.questionnaire.survey.SurveyValidationException.Problem;
import com.example.questionnaire.webhook.WebhookDeliveryRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Survey definitions for admins and creators: create (blank, from a template, or by duplicating),
 * edit the draft as one document, publish, and start a new draft version of a published survey.
 * Access: an admin sees every survey, a creator only their own; anything else is a 404.
 */
@Service
public class SurveyService {

    public static final int MAX_QUESTIONS = 200;
    public static final int MAX_OPTIONS = 50;
    public static final int MAX_SECTIONS = 50;
    static final Pattern QID = Pattern.compile("[A-Za-z0-9_-]{1,36}");

    private final SurveyRepository surveys;
    private final CampaignRepository campaigns;
    private final UserResponseRepository responses;
    private final WebhookDeliveryRepository webhookDeliveries;
    private final TemplateCatalog templates;
    private final ObjectMapper json;

    public SurveyService(SurveyRepository surveys, CampaignRepository campaigns, UserResponseRepository responses,
                         WebhookDeliveryRepository webhookDeliveries, TemplateCatalog templates, ObjectMapper json) {
        this.surveys = surveys;
        this.campaigns = campaigns;
        this.responses = responses;
        this.webhookDeliveries = webhookDeliveries;
        this.templates = templates;
        this.json = json;
    }

    public record Summary(Long id, String key, String title, String status, int latestVersion,
                          Integer publishedVersion, Integer draftVersion, long responses, int campaigns,
                          String ownerName) {
    }

    // ---- queries

    @Transactional(readOnly = true)
    public List<Summary> list(CurrentUser user) {
        requireManager(user);
        List<Survey> list = user.isAdmin() ? surveys.findAllByOrderByIdDesc() : surveys.findByOwnerSubOrderByIdDesc(user.id());
        return list.stream().map(this::summary).toList();
    }

    @Transactional(readOnly = true)
    public SurveyDocument get(Long id, Integer versionNo, CurrentUser user) {
        Survey s = load(id, user);
        SurveyVersion v;
        if (versionNo != null) {
            v = s.version(versionNo);
            if (v == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Version not found");
            }
        } else {
            v = s.draft() != null ? s.draft() : s.latest();
        }
        return toDocument(s, v);
    }

    @Transactional(readOnly = true)
    public Survey load(Long id, CurrentUser user) {
        requireManager(user);
        Survey s = surveys.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Survey not found"));
        if (!user.isAdmin() && !Objects.equals(s.getOwnerSub(), user.id())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Survey not found");
        }
        return s;
    }

    // ---- create / duplicate

    /** A new survey: blank (title only), or from a template; always a draft version 1. */
    @Transactional
    public SurveyDocument create(String title, String template, CurrentUser user) {
        requireManager(user);
        SurveyDocument base;
        if (StringUtils.hasText(template)) {
            base = templates.load(template);
            if (base == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown template " + template);
            }
            base = remapQids(base);
        } else {
            base = new SurveyDocument(null, null, null, null, null, null, null, null, null, null,
                    List.of(new SectionDoc(null, null, List.of())));
        }
        String t = StringUtils.hasText(title) ? title : (base.title() == null ? "" : base.title());
        SurveyDocument doc = new SurveyDocument(null, null, null, null, null, null, null, null, t, base.intro(), base.sections());
        if (!StringUtils.hasText(t)) {
            throw new SurveyValidationException(List.of(new Problem("title", "title is required")));
        }
        Survey s = new Survey();
        s.setOwnerSub(user.id());
        s.setOwnerName(user.name());
        s.setTitle(t);
        s.setKey(MachineNames.unique(MachineNames.fromText(t, 1), existingKeys()));
        SurveyVersion v = newVersion(s, 1);
        s.getVersions().add(v);
        applyDocument(s, v, doc, true);
        s = surveys.save(s);
        return toDocument(s, s.draft());
    }

    /** A copy as a new draft: new survey id and question ids, the same machine names. */
    @Transactional
    public SurveyDocument duplicate(Long id, CurrentUser user) {
        Survey src = load(id, user);
        SurveyVersion from = src.draft() != null ? src.draft() : src.latest();
        SurveyDocument d = remapQids(toDocument(src, from));
        Survey s = new Survey();
        s.setOwnerSub(user.id());
        s.setOwnerName(user.name());
        String t = d.title() + " (copy)";
        s.setTitle(t.length() > 255 ? t.substring(0, 255) : t);
        s.setKey(MachineNames.unique(MachineNames.fromText(s.getTitle(), 1), existingKeys()));
        SurveyVersion v = newVersion(s, 1);
        s.getVersions().add(v);
        applyDocument(s, v, new SurveyDocument(null, null, null, null, null, null, null, null, s.getTitle(), d.intro(), d.sections()), true);
        s = surveys.save(s);
        return toDocument(s, s.draft());
    }

    // ---- edit

    /** Replaces the draft with the document. 409 when there is no draft (publish froze it). */
    @Transactional
    public SurveyDocument saveDraft(Long id, SurveyDocument doc, CurrentUser user) {
        Survey s = load(id, user);
        SurveyVersion v = s.draft();
        if (v == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Version " + s.latest().getVersionNo() + " is published and cannot be changed; start a new version");
        }
        if (doc == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "document required");
        }
        applyDocument(s, v, doc, false);
        s.setTitle(v.getTitle());
        s = surveys.save(s);
        return toDocument(s, s.draft());
    }

    /** Publishes the draft: it becomes immutable and campaigns can use it. */
    @Transactional
    public SurveyDocument publish(Long id, CurrentUser user) {
        Survey s = load(id, user);
        SurveyVersion v = s.draft();
        if (v == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Nothing to publish: the latest version is already published");
        }
        List<Problem> problems = new ArrayList<>();
        if (v.questions().isEmpty()) {
            problems.add(new Problem("sections", "add at least one question before publishing"));
        }
        validate(toDocument(s, v), problems);
        if (!problems.isEmpty()) {
            throw new SurveyValidationException(problems);
        }
        v.setStatus(SurveyVersion.PUBLISHED);
        v.setPublishedAt(LocalDateTime.now());
        s.setTitle(v.getTitle());
        s = surveys.save(s);
        return toDocument(s, s.version(v.getVersionNo()));
    }

    /** Starts the next draft version, copying the latest one (same qids and machine names). */
    @Transactional
    public SurveyDocument newVersion(Long id, CurrentUser user) {
        Survey s = load(id, user);
        if (s.draft() != null) {
            return toDocument(s, s.draft());
        }
        SurveyVersion from = s.latest();
        SurveyDocument d = toDocument(s, from);
        SurveyVersion v = newVersion(s, from.getVersionNo() + 1);
        s.getVersions().add(v);
        applyDocument(s, v, d, false);
        s = surveys.save(s);
        return toDocument(s, s.draft());
    }

    /** Deletes a survey that no campaign uses (an admin may delete one that has campaigns, with all responses). */
    @Transactional
    public void delete(Long id, CurrentUser user) {
        Survey s = load(id, user);
        if (campaigns.existsBySurveyVersion_Survey_Id(id)) {
            if (!user.isAdmin()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Survey has campaigns; only an admin may delete it");
            }
            for (var c : campaigns.findBySurveyVersion_Survey_Id(id)) {
                responses.deleteByCampaignId(c.getId());
                webhookDeliveries.deleteByCampaignId(c.getId());
                campaigns.delete(c);
            }
            campaigns.flush();
        }
        surveys.delete(s);
    }

    // ---- document <-> entities

    private static SurveyVersion newVersion(Survey s, int no) {
        SurveyVersion v = new SurveyVersion();
        v.setSurvey(s);
        v.setVersionNo(no);
        v.setStatus(SurveyVersion.DRAFT);
        return v;
    }

    private Set<String> existingKeys() {
        Set<String> keys = new HashSet<>();
        surveys.findAll().forEach(x -> keys.add(x.getKey()));
        return keys;
    }

    private Summary summary(Survey s) {
        SurveyVersion pub = s.latestPublished();
        SurveyVersion draft = s.draft();
        SurveyVersion latest = s.latest();
        return new Summary(s.getId(), s.getKey(), s.getTitle(), latest != null && latest.isPublished() ? "PUBLISHED" : "DRAFT",
                latest == null ? 0 : latest.getVersionNo(), pub == null ? null : pub.getVersionNo(),
                draft == null ? null : draft.getVersionNo(), responses.countSubmissionsForSurvey(s.getId()),
                campaigns.findBySurveyVersion_Survey_Id(s.getId()).size(), s.getOwnerName());
    }

    public SurveyDocument toDocument(Survey s, SurveyVersion v) {
        List<SectionDoc> sections = new ArrayList<>();
        for (Section sec : v.getSections()) {
            List<QuestionDoc> qs = new ArrayList<>();
            for (Question q : sec.getQuestions()) {
                qs.add(toDoc(q));
            }
            sections.add(new SectionDoc(sec.getId(), sec.getTitle(), qs));
        }
        SurveyVersion pub = s.latestPublished();
        return new SurveyDocument(s.getId(), s.getKey(), v.getId(), v.getVersionNo(), v.getStatus(), !v.isPublished(),
                pub != null, pub == null ? null : pub.getVersionNo(), v.getTitle(), v.getIntro(), sections);
    }

    QuestionDoc toDoc(Question q) {
        List<OptionDoc> opts = new ArrayList<>();
        for (AnswerOption o : q.getOptions()) {
            opts.add(new OptionDoc(o.getValueCode(), o.getText(), o.isAllowOther() ? Boolean.TRUE : null));
        }
        return new QuestionDoc(q.getQid(), q.getMachineName(), q.getType(), q.getText(), q.isRequired(),
                readJson(q.getShowIf(), ShowIf.class), readJson(q.getConfig(), new TypeReference<Map<String, Object>>() {}), opts);
    }

    private <T> T readJson(String s, Class<T> type) {
        try {
            return s == null || s.isBlank() ? null : json.readValue(s, type);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private <T> T readJson(String s, TypeReference<T> type) {
        try {
            return s == null || s.isBlank() ? null : json.readValue(s, type);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private String writeJson(Object o) {
        try {
            return o == null ? null : json.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Fresh question ids for a copy (show-if rules follow); machine names and option values stay. */
    static SurveyDocument remapQids(SurveyDocument d) {
        Map<String, String> map = new HashMap<>();
        d.allQuestions().forEach(q -> map.put(q.qid(), UUID.randomUUID().toString()));
        List<SectionDoc> sections = new ArrayList<>();
        for (SectionDoc sec : d.sections()) {
            List<QuestionDoc> qs = new ArrayList<>();
            for (QuestionDoc q : sec.questions() == null ? List.<QuestionDoc>of() : sec.questions()) {
                ShowIf si = q.showIf() == null ? null
                        : new ShowIf(map.getOrDefault(q.showIf().qid(), q.showIf().qid()), q.showIf().op(), q.showIf().value());
                qs.add(new QuestionDoc(map.get(q.qid()), q.machineName(), q.type(), q.text(), q.required(), si, q.config(), q.options()));
            }
            sections.add(new SectionDoc(null, sec.title(), qs));
        }
        return new SurveyDocument(null, null, null, null, null, null, null, null, d.title(), d.intro(), sections);
    }

    /**
     * Validates the document and rewrites the version's sections and questions from it. A draft never
     * has responses, so replacing its rows is safe; qids and machine names are what stay stable.
     */
    private void applyDocument(Survey s, SurveyVersion v, SurveyDocument doc, boolean fresh) {
        List<Problem> problems = new ArrayList<>();
        validate(doc, problems);

        // Names and ids already used by published versions of this survey (their columns are frozen).
        Map<String, String> frozenNames = new HashMap<>();
        for (SurveyVersion pv : s.getVersions()) {
            if (pv.isPublished()) {
                pv.questions().forEach(q -> frozenNames.put(q.getQid(), q.getMachineName()));
            }
        }
        // The draft's own current names (kept when the client omits one).
        Map<String, String> currentNames = new HashMap<>();
        v.questions().forEach(q -> currentNames.put(q.getQid(), q.getMachineName()));

        Set<String> usedNames = new HashSet<>(frozenNames.values());
        Map<String, String> chosen = new LinkedHashMap<>();
        int pos = 0;
        int index = 0;
        // First pass: names the client fixed (or that are frozen), so generated names avoid them.
        for (QuestionDoc q : doc.allQuestions()) {
            index++;
            String qid = q.qid();
            if (qid == null) {
                continue;
            }
            String frozen = frozenNames.get(qid);
            if (frozen != null) {
                if (StringUtils.hasText(q.machineName()) && !q.machineName().equals(frozen)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "machine name of published question " + frozen + " cannot change");
                }
                chosen.put(qid, frozen);
            } else if (StringUtils.hasText(q.machineName())) {
                if (MachineNames.isValid(q.machineName())) {
                    chosen.put(qid, q.machineName());
                }
            } else if (currentNames.get(qid) != null) {
                chosen.put(qid, currentNames.get(qid));
            }
        }
        Set<String> seen = new HashSet<>();
        for (var e : chosen.entrySet()) {
            if (!frozenNames.containsKey(e.getKey()) && (usedNames.contains(e.getValue()) || !seen.add(e.getValue()))) {
                problems.add(new Problem("machineName", "duplicate machine name " + e.getValue()));
            }
        }
        if (!problems.isEmpty()) {
            throw new SurveyValidationException(problems);
        }
        usedNames.addAll(chosen.values());

        v.setTitle(doc.title().trim());
        v.setIntro(StringUtils.hasText(doc.intro()) ? doc.intro().trim() : null);
        v.getSections().clear();
        int secIdx = 0;
        int qIdx = 0;
        Set<String> usedQids = new HashSet<>();
        for (SectionDoc sd : doc.sections() == null ? List.<SectionDoc>of() : doc.sections()) {
            Section sec = new Section();
            sec.setSurveyVersion(v);
            sec.setTitle(StringUtils.hasText(sd.title()) ? sd.title().trim() : null);
            sec.setOrderIndex(secIdx++);
            for (QuestionDoc qd : sd.questions() == null ? List.<QuestionDoc>of() : sd.questions()) {
                qIdx++;
                Question q = new Question();
                String qid = qd.qid() != null ? qd.qid() : UUID.randomUUID().toString();
                usedQids.add(qid);
                String name = chosen.get(qid);
                if (name == null) {
                    name = MachineNames.unique(MachineNames.fromText(qd.text(), qIdx), usedNames);
                    usedNames.add(name);
                }
                q.setQid(qid);
                q.setMachineName(name);
                q.setText(qd.text().trim());
                q.setType(QuestionType.parse(qd.type()).name());
                q.setRequired(qd.required());
                q.setOrderIndex(qIdx);
                q.setSurveyVersion(v);
                q.setSection(sec);
                q.setShowIf(qd.showIf() == null || qd.showIf().qid() == null ? null : writeJson(qd.showIf()));
                q.setConfig(configFor(QuestionType.parse(qd.type()), qd.config()));
                Set<String> codes = new LinkedHashSet<>();
                int oi = 0;
                for (OptionDoc od : qd.options() == null ? List.<OptionDoc>of() : qd.options()) {
                    if (!QuestionType.parse(qd.type()).isChoice()) {
                        break;
                    }
                    oi++;
                    AnswerOption o = new AnswerOption();
                    o.setText(od.text().trim());
                    o.setOrderIndex(oi);
                    o.setAllowOther(Boolean.TRUE.equals(od.allowOther()));
                    String code = StringUtils.hasText(od.value()) ? od.value() : MachineNames.fromText(od.text(), oi);
                    code = MachineNames.unique(code, codes);
                    codes.add(code);
                    o.setValueCode(code);
                    q.addOption(o);
                }
                sec.getQuestions().add(q);
            }
            v.getSections().add(sec);
        }
    }

    private String configFor(QuestionType t, Map<String, Object> config) {
        if (t == QuestionType.RATING) {
            Object max = config == null ? null : config.get("max");
            return writeJson(Map.of("max", max == null ? 5 : ((Number) max).intValue()));
        }
        return null;
    }

    // ---- validation

    /** Collects problems with the document's shape; the paths look like sections[0].questions[1].text. */
    void validate(SurveyDocument doc, List<Problem> out) {
        if (doc == null || !StringUtils.hasText(doc.title()) || doc.title().length() > 255) {
            out.add(new Problem("title", "title is required (max 255 chars)"));
        }
        if (doc != null && doc.intro() != null && doc.intro().length() > 2000) {
            out.add(new Problem("intro", "intro max 2000 chars"));
        }
        if (doc == null || doc.sections() == null) {
            out.add(new Problem("sections", "sections are required"));
            return;
        }
        if (doc.sections().size() > MAX_SECTIONS) {
            out.add(new Problem("sections", "too many sections"));
        }
        if (doc.allQuestions().size() > MAX_QUESTIONS) {
            out.add(new Problem("sections", "too many questions (max " + MAX_QUESTIONS + ")"));
        }
        List<ShowIfEvaluator.Node> nodes = new ArrayList<>();
        List<String> paths = new ArrayList<>();
        Set<String> qids = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (int si = 0; si < doc.sections().size(); si++) {
            SectionDoc sd = doc.sections().get(si);
            if (sd == null || sd.questions() == null) {
                out.add(new Problem("sections[" + si + "]", "questions are required"));
                continue;
            }
            if (sd.title() != null && sd.title().length() > 255) {
                out.add(new Problem("sections[" + si + "].title", "section title max 255 chars"));
            }
            for (int qi = 0; qi < sd.questions().size(); qi++) {
                String p = "sections[" + si + "].questions[" + qi + "]";
                QuestionDoc q = sd.questions().get(qi);
                QuestionType t = q == null ? null : QuestionType.parse(q.type());
                if (q == null || t == null) {
                    out.add(new Problem(p + ".type", "unknown question type " + (q == null ? null : q.type())));
                    continue;
                }
                if (!StringUtils.hasText(q.text()) || q.text().length() > 255) {
                    out.add(new Problem(p + ".text", "question text is required (max 255 chars)"));
                }
                if (q.qid() != null && (!QID.matcher(q.qid()).matches() || !qids.add(q.qid()))) {
                    out.add(new Problem(p + ".qid", "question id is invalid or repeated"));
                }
                if (StringUtils.hasText(q.machineName())) {
                    if (!MachineNames.isValid(q.machineName())) {
                        out.add(new Problem(p + ".machineName", "machine name must be snake_case (a-z, 0-9, _), start with a letter, max 40"));
                    } else if (!names.add(q.machineName())) {
                        out.add(new Problem(p + ".machineName", "duplicate machine name " + q.machineName()));
                    }
                }
                Set<String> optionValues = null;
                if (t.isChoice()) {
                    List<OptionDoc> opts = q.options() == null ? List.of() : q.options();
                    if (opts.size() < 2) {
                        out.add(new Problem(p + ".options", "a choice question needs at least 2 options"));
                    }
                    if (opts.size() > MAX_OPTIONS) {
                        out.add(new Problem(p + ".options", "too many options (max " + MAX_OPTIONS + ")"));
                    }
                    optionValues = new HashSet<>();
                    Set<String> given = new HashSet<>();
                    boolean other = false;
                    for (int oi = 0; oi < opts.size(); oi++) {
                        OptionDoc o = opts.get(oi);
                        if (o == null || !StringUtils.hasText(o.text()) || o.text().length() > 255) {
                            out.add(new Problem(p + ".options[" + oi + "].text", "option text is required (max 255 chars)"));
                            continue;
                        }
                        if (StringUtils.hasText(o.value())) {
                            if (!given.add(o.value())) {
                                out.add(new Problem(p + ".options[" + oi + "].value", "duplicate option value"));
                            }
                            optionValues.add(o.value());
                        } else {
                            optionValues.add(MachineNames.fromText(o.text(), oi + 1));
                        }
                        other |= Boolean.TRUE.equals(o.allowOther());
                    }
                    if (t == QuestionType.OTHER && !other) {
                        out.add(new Problem(p + ".options", "an 'other (please specify)' question needs an option with allowOther"));
                    }
                    if (t != QuestionType.OTHER && other) {
                        out.add(new Problem(p + ".options", "allowOther is only for 'other (please specify)' questions"));
                    }
                    if (optionValues.size() < opts.size()) {
                        optionValues = null; // duplicates already reported; skip the show-if value check
                    }
                }
                if (t == QuestionType.RATING) {
                    Object max = q.config() == null ? null : q.config().get("max");
                    if (max != null && !(max instanceof Number n && (n.intValue() == 5 || n.intValue() == 10))) {
                        out.add(new Problem(p + ".config.max", "rating max must be 5 or 10"));
                    }
                }
                nodes.add(new ShowIfEvaluator.Node(q.qid() == null ? "#" + nodes.size() : q.qid(), t, q.showIf(), optionValues));
                paths.add(p);
            }
        }
        for (ShowIfEvaluator.Problem p : ShowIfEvaluator.validate(nodes)) {
            out.add(new Problem(paths.get(p.index()) + ".showIf", p.message()));
        }
        if (!out.isEmpty()) {
            throw new SurveyValidationException(out);
        }
    }

    private static void requireManager(CurrentUser user) {
        if (user == null || !user.canManageCampaigns()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "admin or creator role required");
        }
    }
}
