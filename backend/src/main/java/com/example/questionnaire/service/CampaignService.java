package com.example.questionnaire.service;

import com.example.questionnaire.dto.CampaignDTO;
import com.example.questionnaire.dto.CampaignResultsDTO;
import com.example.questionnaire.mail.MessageTemplates;
import com.example.questionnaire.model.AnswerOption;
import com.example.questionnaire.model.Campaign;
import com.example.questionnaire.model.Question;
import com.example.questionnaire.model.QuestionType;
import com.example.questionnaire.model.Survey;
import com.example.questionnaire.model.SurveyVersion;
import com.example.questionnaire.model.UserResponse;
import com.example.questionnaire.repository.CampaignRepository;
import com.example.questionnaire.repository.RecipientListRepository;
import com.example.questionnaire.repository.SurveyRepository;
import com.example.questionnaire.repository.UserResponseRepository;
import com.example.questionnaire.security.CurrentUser;
import com.example.questionnaire.security.ShareTokens;
import com.example.questionnaire.survey.SurveyDocument;
import com.example.questionnaire.survey.SurveyService;
import com.example.questionnaire.webhook.WebhookDeliveryRepository;
import com.example.questionnaire.webhook.WebhookProperties;
import com.example.questionnaire.webhook.WebhookService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Campaigns: a published survey version sent to people through a share link. Access rules: an admin
 * sees and manages every campaign and may delete; a creator only the ones they created (no delete).
 * A campaign the caller may not see is reported as 404.
 */
@Service
public class CampaignService {

    private final CampaignRepository campaignRepository;
    private final SurveyRepository surveys;
    private final UserResponseRepository responseRepository;
    private final RecipientListRepository recipientLists;
    private final String publicUrl;
    private final WebhookProperties webhookProps;
    private final WebhookDeliveryRepository webhookDeliveries;
    private final ApplicationEventPublisher events;
    private final SurveyService surveyService;
    private final com.example.questionnaire.repository.RecipientTokenRepository recipientTokens;
    private final com.example.questionnaire.repository.MailDeliveryRepository mailDeliveries;
    private final com.example.questionnaire.repository.CampaignRecipientRepository campaignRecipients;

    public CampaignService(CampaignRepository campaignRepository, SurveyRepository surveys,
                           UserResponseRepository responseRepository, RecipientListRepository recipientLists,
                           @Value("${app.public-url:}") String publicUrl, WebhookProperties webhookProps,
                           WebhookDeliveryRepository webhookDeliveries, ApplicationEventPublisher events,
                           SurveyService surveyService,
                           com.example.questionnaire.repository.RecipientTokenRepository recipientTokens,
                           com.example.questionnaire.repository.MailDeliveryRepository mailDeliveries,
                           com.example.questionnaire.repository.CampaignRecipientRepository campaignRecipients) {
        this.recipientTokens = recipientTokens;
        this.mailDeliveries = mailDeliveries;
        this.campaignRecipients = campaignRecipients;
        this.events = events;
        this.surveyService = surveyService;
        this.campaignRepository = campaignRepository;
        this.surveys = surveys;
        this.responseRepository = responseRepository;
        this.recipientLists = recipientLists;
        this.webhookProps = webhookProps;
        this.webhookDeliveries = webhookDeliveries;
        String p = publicUrl == null ? "" : publicUrl.trim();
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        this.publicUrl = p;
    }

    /** Published when a campaign stops accepting responses; webhooks act on it after commit. */
    public record CampaignClosed(Long campaignId) {}

    @Transactional(readOnly = true)
    public List<CampaignDTO> getAllCampaigns(CurrentUser user) {
        requireManager(user);
        List<Campaign> list = user.isAdmin()
                ? campaignRepository.findAllByOrderByIdDesc()
                : campaignRepository.findByOwnerSubOrderByIdDesc(user.id());
        return list.stream().map(this::convertToDTO).toList();
    }

    @Transactional(readOnly = true)
    public CampaignDTO getCampaign(Long id, CurrentUser user) {
        return convertToDTO(load(id, user));
    }

    /** Creates a campaign from a published survey; a draft-only survey is a 409. */
    @Transactional
    public CampaignDTO createCampaign(CampaignDTO dto, CurrentUser user) {
        requireManager(user);
        if (dto == null || dto.getSurveyId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "surveyId is required");
        }
        Survey survey = surveys.findById(dto.getSurveyId())
                .filter(s -> user.isAdmin() || Objects.equals(s.getOwnerSub(), user.id()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Survey not found"));
        SurveyVersion version = dto.getSurveyVersion() == null ? survey.latestPublished() : survey.version(dto.getSurveyVersion());
        if (version == null) {
            throw new ResponseStatusException(dto.getSurveyVersion() == null ? HttpStatus.CONFLICT : HttpStatus.NOT_FOUND,
                    dto.getSurveyVersion() == null ? "Publish the survey before creating a campaign" : "Version not found");
        }
        if (!version.isPublished()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Version " + version.getVersionNo() + " is a draft; publish it first");
        }
        String name = StringUtils.hasText(dto.getName()) ? dto.getName().trim() : version.getTitle();
        validateScalars(name, dto);
        Campaign c = new Campaign();
        c.setName(name);
        c.setSurveyVersion(version);
        c.setStartDate(dto.getStartDate());
        c.setEndDate(dto.getEndDate());
        c.setActive(dto.getActive() == null || dto.getActive());
        c.setRequireLogin(dto.isRequireLogin());
        c.setOwnerSub(user.id());
        c.setOwnerName(user.name());
        c.setShareToken(ShareTokens.generate());
        c.setRecipientListId(checkList(dto.getRecipientListId(), user));
        if (StringUtils.hasText(dto.getWebhookUrl())) {
            WebhookService.apply(webhookProps, c, dto.getWebhookUrl(), dto.getWebhookEvents());
        }
        applyOptions(c, dto);
        return convertToDTO(campaignRepository.save(c));
    }

    /**
     * Compatibility for callers of the pre-SURVEY-2 API (the FaaS survey-create function): a body with questions and
     * no surveyId creates a survey, publishes it, then the campaign, all in one transaction (any failure leaves
     * nothing behind). The old MULTIPLE_CHOICE meant "pick one", so it becomes SINGLE_CHOICE; TEXT becomes SHORT_TEXT.
     */
    @Transactional
    public CampaignDTO createLegacyCampaign(CampaignDTO dto, CurrentUser user) {
        requireManager(user);
        String title = dto.getName();
        if (!StringUtils.hasText(title)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "title is required");
        }
        // questions go in by orderIndex (the old API's ordering), ties and missing indexes keep the given order
        List<CampaignDTO.LegacyQuestion> given = new ArrayList<>(dto.getQuestions());
        for (int k = 0; k < given.size(); k++) {
            if (given.get(k) == null || !StringUtils.hasText(given.get(k).getText())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "question " + (k + 1) + ": text is required");
            }
            if (given.get(k).getOrderIndex() == null) {
                given.get(k).setOrderIndex(k + 1);
            }
        }
        given.sort(java.util.Comparator.comparing(CampaignDTO.LegacyQuestion::getOrderIndex)); // stable
        List<SurveyDocument.QuestionDoc> ordered = new ArrayList<>();
        for (CampaignDTO.LegacyQuestion lq : given) {
            List<SurveyDocument.OptionDoc> opts = new ArrayList<>();
            if (lq.getOptions() != null) {
                List<CampaignDTO.LegacyOption> os = new ArrayList<>(lq.getOptions());
                os.sort(java.util.Comparator.comparing(o -> o.getOrderIndex() == null ? 0 : o.getOrderIndex()));
                os.forEach(o -> opts.add(new SurveyDocument.OptionDoc(null, o.getText(), null)));
            }
            ordered.add(new SurveyDocument.QuestionDoc(null, lq.getMachineName(), legacyType(lq.getType(), !opts.isEmpty()),
                    lq.getText(), lq.getRequired() == null || lq.getRequired(), null, null, opts));
        }
        SurveyDocument created = surveyService.create(title.trim(), null, user);
        SurveyDocument body = new SurveyDocument(null, null, null, null, null, null, null, null, title.trim(),
                StringUtils.hasText(dto.getDescription()) ? dto.getDescription() : null,
                List.of(new SurveyDocument.SectionDoc(null, null, ordered)));
        surveyService.saveDraft(created.id(), body, user);
        surveyService.publish(created.id(), user);
        CampaignDTO create = new CampaignDTO();
        create.setSurveyId(created.id());
        create.setName(title.trim());
        create.setActive(dto.getActive());
        create.setRequireLogin(dto.isRequireLogin());
        create.setStartDate(dto.getStartDate());
        create.setEndDate(dto.getEndDate());
        create.setWebhookUrl(dto.getWebhookUrl());
        create.setWebhookEvents(dto.getWebhookEvents());
        create.setOpenLinkEnabled(true); // the old API's share link is the open link
        CampaignDTO out = createCampaign(create, user);
        Campaign saved = campaignRepository.findById(out.getId()).orElseThrow();
        out.setQuestions(saved.getSurveyVersion().questions().stream().map(q -> {
            CampaignDTO.LegacyQuestion lq = new CampaignDTO.LegacyQuestion();
            lq.setId(q.getId());
            lq.setText(q.getText());
            lq.setType(q.getType());
            lq.setRequired(q.isRequired());
            lq.setOrderIndex(q.getOrderIndex());
            lq.setMachineName(q.getMachineName());
            lq.setOptions(q.getOptions().stream().map(o -> {
                CampaignDTO.LegacyOption lo = new CampaignDTO.LegacyOption();
                lo.setId(o.getId());
                lo.setText(o.getText());
                lo.setOrderIndex(o.getOrderIndex());
                return lo;
            }).toList());
            return lq;
        }).toList());
        return out;
    }

    private static String legacyType(String type, boolean hasOptions) {
        if (!StringUtils.hasText(type)) {
            return (hasOptions ? QuestionType.SINGLE_CHOICE : QuestionType.SHORT_TEXT).name();
        }
        return switch (type.trim().toUpperCase()) {
            case "MULTIPLE_CHOICE", "CHOICE" -> QuestionType.SINGLE_CHOICE.name();
            case "TEXT" -> QuestionType.SHORT_TEXT.name();
            default -> type.trim().toUpperCase();
        };
    }

    @Transactional
    public CampaignDTO updateCampaign(Long id, CampaignDTO dto, CurrentUser user) {
        Campaign c = load(id, user);
        String name = StringUtils.hasText(dto.getName()) ? dto.getName().trim() : c.getName();
        validateScalars(name, dto);
        boolean active = dto.getActive() == null ? c.isActive() : dto.getActive();
        if (c.isActive() && !active) {
            events.publishEvent(new CampaignClosed(c.getId()));
        }
        c.setName(name);
        c.setStartDate(dto.getStartDate());
        c.setEndDate(dto.getEndDate());
        c.setActive(active);
        c.setRequireLogin(dto.isRequireLogin());
        if (dto.getRecipientListId() != null) {
            c.setRecipientListId(dto.getRecipientListId() <= 0 ? null : checkList(dto.getRecipientListId(), user));
        }
        WebhookService.apply(webhookProps, c, dto.getWebhookUrl(), dto.getWebhookEvents());
        applyOptions(c, dto);
        return convertToDTO(campaignRepository.save(c));
    }

    /** {@code PUT /api/campaigns/{id}/messages}: messages and link options only. */
    @Transactional
    public CampaignDTO updateMessages(Long id, CampaignDTO dto, CurrentUser user) {
        Campaign c = load(id, user);
        applyOptions(c, dto);
        return convertToDTO(campaignRepository.save(c));
    }

    /** Validates and applies the SURVEY-3 fields that are present (null = unchanged, "" = default). */
    private static void applyOptions(Campaign c, CampaignDTO dto) {
        if (dto.getOpenLinkEnabled() != null) c.setOpenLinkEnabled(dto.getOpenLinkEnabled());
        if (dto.getAllowEdit() != null) c.setAllowEdit(dto.getAllowEdit());
        if (dto.getCarryAttributes() != null) c.setCarryAttributes(dto.getCarryAttributes());
        if (dto.getInviteSubject() != null) {
            if (!dto.getInviteSubject().isBlank()) MessageTemplates.validate("invite subject", dto.getInviteSubject(), MessageTemplates.MAX_SUBJECT, false);
            c.setInviteSubject(blankToNull(dto.getInviteSubject()));
        }
        if (dto.getInviteBody() != null) {
            if (!dto.getInviteBody().isBlank()) MessageTemplates.validate("invite body", dto.getInviteBody(), MessageTemplates.MAX_BODY, true);
            c.setInviteBody(blankToNull(dto.getInviteBody()));
        }
        if (dto.getReminderSubject() != null) {
            if (!dto.getReminderSubject().isBlank()) MessageTemplates.validate("reminder subject", dto.getReminderSubject(), MessageTemplates.MAX_SUBJECT, false);
            c.setReminderSubject(blankToNull(dto.getReminderSubject()));
        }
        if (dto.getReminderBody() != null) {
            if (!dto.getReminderBody().isBlank()) MessageTemplates.validate("reminder body", dto.getReminderBody(), MessageTemplates.MAX_BODY, true);
            c.setReminderBody(blankToNull(dto.getReminderBody()));
        }
        if (dto.getThankYouTitle() != null) {
            if (dto.getThankYouTitle().length() > 200) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "thank-you title is longer than 200 characters");
            }
            c.setThankYouTitle(blankToNull(dto.getThankYouTitle()));
        }
        if (dto.getThankYouBody() != null) {
            if (dto.getThankYouBody().length() > 2000) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "thank-you text is longer than 2000 characters");
            }
            c.setThankYouBody(blankToNull(dto.getThankYouBody()));
        }
        if (dto.getReminderDays() != null) {
            List<Integer> days = dto.getReminderDays().stream().filter(Objects::nonNull).distinct().sorted().toList();
            if (days.size() > 5 || days.stream().anyMatch(d -> d < 1 || d > 60)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "reminderDays: up to 5 whole days, each 1 to 60");
            }
            c.setReminderDays(days.isEmpty() ? null : days.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")));
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    @Transactional
    public void deleteCampaign(Long id, CurrentUser user) {
        Campaign c = load(id, user);
        if (!user.isAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only an admin may delete campaigns");
        }
        responseRepository.deleteByCampaignId(c.getId());
        recipientTokens.deleteByCampaignId(c.getId());
        mailDeliveries.deleteByCampaignId(c.getId());
        campaignRecipients.deleteByCampaignId(c.getId());
        webhookDeliveries.deleteByCampaignId(c.getId());
        campaignRepository.delete(c);
    }

    /** New share token; the old link stops working (404). */
    @Transactional
    public CampaignDTO rotateShareToken(Long id, CurrentUser user) {
        Campaign c = load(id, user);
        c.setShareToken(ShareTokens.generate());
        return convertToDTO(campaignRepository.save(c));
    }

    /** Close (open=false) or reopen the campaign; a closed campaign's link answers 410. */
    @Transactional
    public CampaignDTO setOpen(Long id, boolean open, CurrentUser user) {
        Campaign c = load(id, user);
        if (c.isActive() && !open) {
            events.publishEvent(new CampaignClosed(c.getId()));
        }
        c.setActive(open);
        return convertToDTO(campaignRepository.save(c));
    }

    /** Moves the campaign to another published version of its survey (default: the latest). New answers record that version. */
    @Transactional
    public CampaignDTO upgrade(Long id, Integer versionNo, CurrentUser user) {
        Campaign c = load(id, user);
        Survey s = c.getSurveyVersion().getSurvey();
        SurveyVersion target = versionNo == null ? s.latestPublished() : s.version(versionNo);
        if (target == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Version not found");
        }
        if (!target.isPublished()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Version " + target.getVersionNo() + " is not published");
        }
        c.setSurveyVersion(target);
        return convertToDTO(campaignRepository.save(c));
    }

    /** Counts a batch of invitation emails against the campaign (sent/responded tracking). */
    @Transactional
    public void recordInvites(Long id, int sent) {
        campaignRepository.findById(id).ifPresent(c -> {
            c.setInvitesSent(c.getInvitesSent() + sent);
            campaignRepository.save(c);
        });
    }

    /** Per question (grouped by machine name, so versions combine): option counts, averages, free-text answers. */
    @Transactional(readOnly = true)
    public CampaignResultsDTO getResults(Long id, CurrentUser user) {
        Campaign c = load(id, user);
        CampaignResultsDTO out = new CampaignResultsDTO();
        out.setCampaignId(c.getId());
        out.setTitle(c.getName());
        out.setSurveyId(c.getSurveyVersion().getSurvey().getId());
        out.setSubmissions(responseRepository.countSubmissions(c.getId()));
        Map<String, CampaignResultsDTO.QuestionResult> byName = new LinkedHashMap<>();
        Map<String, double[]> sums = new LinkedHashMap<>();
        for (Question q : c.getSurveyVersion().questions()) {
            CampaignResultsDTO.QuestionResult qr = new CampaignResultsDTO.QuestionResult();
            qr.setQuestionId(q.getId());
            qr.setText(q.getText());
            setTypes(qr, q);
            qr.setMachineName(q.getMachineName());
            prefill(qr, q);
            byName.put(q.getMachineName(), qr);
            out.getQuestions().add(qr);
        }
        for (UserResponse r : responseRepository.findByCampaign_Id(c.getId())) {
            Question q = r.getQuestion();
            CampaignResultsDTO.QuestionResult qr = byName.get(q.getMachineName());
            if (qr == null) {
                qr = new CampaignResultsDTO.QuestionResult();
                qr.setText(q.getText());
                setTypes(qr, q);
                qr.setMachineName(q.getMachineName());
                byName.put(q.getMachineName(), qr);
                out.getQuestions().add(qr);
            }
            if (r.getSelectedOption() != null) {
                AnswerOption sel = r.getSelectedOption();
                CampaignResultsDTO.OptionCount oc = qr.getOptions().stream()
                        .filter(o -> Objects.equals(o.getValue(), sel.getValueCode())).findFirst().orElse(null);
                if (oc == null) {
                    oc = new CampaignResultsDTO.OptionCount(sel.getId(), sel.getValueCode(), sel.getText(), 0);
                    qr.getOptions().add(oc);
                }
                oc.setCount(oc.getCount() + 1);
                qr.setAnswered(qr.getAnswered() + 1);
                if (StringUtils.hasText(r.getTextResponse())) {
                    qr.getTextAnswers().add(r.getTextResponse());
                }
            } else if (r.getNumericResponse() != null) {
                String v = String.valueOf(Math.round(r.getNumericResponse()));
                qr.getOptions().stream().filter(o -> o.getValue().equals(v)).findFirst()
                        .ifPresent(o -> o.setCount(o.getCount() + 1));
                double[] s = sums.computeIfAbsent(q.getMachineName(), k -> new double[2]);
                s[0] += r.getNumericResponse();
                s[1]++;
                qr.setAnswered(qr.getAnswered() + 1);
            } else if (StringUtils.hasText(r.getTextResponse())) {
                QuestionType t = q.questionType();
                if (t == QuestionType.YES_NO) {
                    qr.getOptions().stream().filter(o -> o.getValue().equals(r.getTextResponse())).findFirst()
                            .ifPresent(o -> o.setCount(o.getCount() + 1));
                } else {
                    qr.getTextAnswers().add(r.getTextResponse());
                }
                qr.setAnswered(qr.getAnswered() + 1);
            }
        }
        sums.forEach((k, s) -> byName.get(k).setAverage(s[0] / s[1]));
        return out;
    }

    /**
     * {@code questionType} is exact. {@code type} keeps the pre-SURVEY-2 contract for free-text questions:
     * the FaaS survey-results function lists a question's textAnswers only when {@code type === 'TEXT'}.
     */
    private static void setTypes(CampaignResultsDTO.QuestionResult qr, Question q) {
        qr.setQuestionType(q.getType());
        QuestionType t = q.questionType();
        boolean text = t == QuestionType.SHORT_TEXT || t == QuestionType.LONG_TEXT || t == QuestionType.DATE;
        qr.setType(text ? "TEXT" : q.getType());
    }

    private static void prefill(CampaignResultsDTO.QuestionResult qr, Question q) {
        QuestionType t = q.questionType();
        if (t == null) {
            return;
        }
        if (t.isChoice()) {
            for (AnswerOption o : q.getOptions()) {
                qr.getOptions().add(new CampaignResultsDTO.OptionCount(o.getId(), o.getValueCode(), o.getText(), 0));
            }
        } else if (t == QuestionType.YES_NO) {
            qr.getOptions().add(new CampaignResultsDTO.OptionCount(null, "yes", "Yes", 0));
            qr.getOptions().add(new CampaignResultsDTO.OptionCount(null, "no", "No", 0));
        } else if (t == QuestionType.RATING || t == QuestionType.NPS) {
            int min = t == QuestionType.NPS ? 0 : 1;
            int max = t == QuestionType.NPS ? 10 : ratingMax(q);
            for (int i = min; i <= max; i++) {
                qr.getOptions().add(new CampaignResultsDTO.OptionCount(null, String.valueOf(i), String.valueOf(i), 0));
            }
        }
    }

    /** The scale's top for a rating question (5 or 10). */
    public static int ratingMax(Question q) {
        String cfg = q.getConfig();
        return cfg != null && cfg.contains("10") ? 10 : 5;
    }

    /** Loads a campaign the user may manage, else 404. */
    @Transactional(readOnly = true)
    public Campaign load(Long id, CurrentUser user) {
        requireManager(user);
        Campaign c = campaignRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Campaign not found"));
        if (!user.isAdmin() && !Objects.equals(c.getOwnerSub(), user.id())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Campaign not found");
        }
        return c;
    }

    /** A campaign without an access check, for the app's own background work (never for a request). */
    @Transactional(readOnly = true)
    public Campaign loadUnchecked(Long id) {
        return campaignRepository.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Campaign not found"));
    }

    public String shareUrl(String token) {
        if (token == null) {
            return null;
        }
        return publicUrl + "/r/" + token;
    }

    /** Gives campaigns without a token one (run at startup). */
    @Transactional
    public int backfillShareTokens() {
        List<Campaign> missing = campaignRepository.findByShareTokenIsNull();
        missing.forEach(c -> c.setShareToken(ShareTokens.generate()));
        campaignRepository.saveAll(missing);
        return missing.size();
    }

    private Long checkList(Long listId, CurrentUser user) {
        if (listId == null) {
            return null;
        }
        return recipientLists.findById(listId)
                .filter(l -> user.isAdmin() || Objects.equals(l.getOwnerSub(), user.id()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Recipient list not found")).getId();
    }

    private static void requireManager(CurrentUser user) {
        if (user == null || !user.canManageCampaigns()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "admin or creator role required");
        }
    }

    private static void validateScalars(String name, CampaignDTO dto) {
        if (!StringUtils.hasText(name) || name.length() > 255) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "name is required (max 255 chars)");
        }
        if (dto.getStartDate() != null && dto.getEndDate() != null && dto.getEndDate().isBefore(dto.getStartDate())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "endDate is before startDate");
        }
    }

    public CampaignDTO convertToDTO(Campaign c) {
        CampaignDTO dto = new CampaignDTO();
        SurveyVersion v = c.getSurveyVersion();
        dto.setId(c.getId());
        dto.setName(c.getName());
        dto.setSurveyId(v.getSurvey().getId());
        dto.setSurveyKey(v.getSurvey().getKey());
        dto.setSurveyVersionId(v.getId());
        dto.setSurveyVersion(v.getVersionNo());
        dto.setStartDate(c.getStartDate());
        dto.setEndDate(c.getEndDate());
        dto.setActive(c.isActive());
        dto.setRequireLogin(c.isRequireLogin());
        dto.setShareToken(c.getShareToken());
        dto.setShareUrl(shareUrl(c.getShareToken()));
        dto.setAcceptingResponses(c.isAcceptingResponses(LocalDateTime.now()));
        dto.setOwnerName(c.getOwnerName());
        dto.setWebhookUrl(c.getWebhookUrl());
        dto.setWebhookEvents(c.getWebhookUrl() == null ? null : WebhookService.events(c));
        dto.setRecipientListId(c.getRecipientListId());
        dto.setInvitesSent(c.getInvitesSent());
        dto.setInviteSubject(c.getInviteSubject());
        dto.setInviteBody(c.getInviteBody());
        dto.setReminderSubject(c.getReminderSubject());
        dto.setReminderBody(c.getReminderBody());
        dto.setReminderDays(c.reminderDayList());
        dto.setThankYouTitle(c.getThankYouTitle());
        dto.setThankYouBody(c.getThankYouBody());
        dto.setOpenLinkEnabled(c.isOpenLinkEnabled());
        dto.setAllowEdit(c.isAllowEdit());
        dto.setCarryAttributes(c.isCarryAttributes());
        SurveyVersion latest = v.getSurvey().latestPublished();
        if (latest != null && latest.getVersionNo() > v.getVersionNo()) {
            dto.setNewerVersionAvailable(latest.getVersionNo());
        }
        if (c.getId() != null) {
            dto.setResponseCount(responseRepository.countSubmissions(c.getId()));
        }
        return dto;
    }
}
