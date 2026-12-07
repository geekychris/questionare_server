package com.example.questionnaire.controller;

import com.example.questionnaire.dto.CampaignDTO;
import com.example.questionnaire.dto.CampaignResultsDTO;
import com.example.questionnaire.security.CurrentUser;
import com.example.questionnaire.service.CampaignService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Campaign API (roles admin/creator; see SecurityConfig): a published survey version sent to people.
 * Every state-changing call needs the CSRF token from {@code GET /api/csrf} in {@code X-CSRF-TOKEN}.
 */
@RestController
@RequestMapping("/api/campaigns")
public class CampaignController {
    private static final Logger log = LoggerFactory.getLogger(CampaignController.class);

    private final CampaignService campaignService;

    public CampaignController(CampaignService campaignService) {
        this.campaignService = campaignService;
    }

    @GetMapping
    public List<CampaignDTO> getAllCampaigns(Authentication auth) {
        return campaignService.getAllCampaigns(CurrentUser.from(auth));
    }

    @GetMapping("/{id}")
    public CampaignDTO getCampaign(@PathVariable Long id, Authentication auth) {
        return campaignService.getCampaign(id, CurrentUser.from(auth));
    }

    @PostMapping
    public ResponseEntity<CampaignDTO> createCampaign(@RequestBody CampaignDTO dto, Authentication auth) {
        CurrentUser user = CurrentUser.from(auth);
        // pre-SURVEY-2 callers (FaaS survey-create function) send questions and no surveyId
        boolean legacy = dto != null && dto.getSurveyId() == null && dto.getQuestions() != null && !dto.getQuestions().isEmpty();
        CampaignDTO saved = legacy ? campaignService.createLegacyCampaign(dto, user) : campaignService.createCampaign(dto, user);
        log.info("campaign {} created by {} from survey {} v{}", saved.getId(), user.name(), saved.getSurveyId(), saved.getSurveyVersion());
        return ResponseEntity.status(HttpStatus.CREATED).body(saved);
    }

    @PutMapping("/{id}")
    public CampaignDTO updateCampaign(@PathVariable Long id, @RequestBody CampaignDTO dto, Authentication auth) {
        return campaignService.updateCampaign(id, dto, CurrentUser.from(auth));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteCampaign(@PathVariable Long id, Authentication auth) {
        CurrentUser user = CurrentUser.from(auth);
        campaignService.deleteCampaign(id, user);
        log.info("campaign {} deleted by {}", id, user.name());
        return ResponseEntity.noContent().build();
    }

    /** Moves the campaign to the survey's latest published version (or {@code {"version": n}}). */
    @PostMapping("/{id}/upgrade")
    public CampaignDTO upgrade(@PathVariable Long id, @RequestBody(required = false) Map<String, Integer> body, Authentication auth) {
        return campaignService.upgrade(id, body == null ? null : body.get("version"), CurrentUser.from(auth));
    }

    /** The respondent link: {@code {token, url, open, requireLogin}}. */
    @GetMapping("/{id}/share")
    public Map<String, Object> getShare(@PathVariable Long id, Authentication auth) {
        return share(campaignService.getCampaign(id, CurrentUser.from(auth)));
    }

    /** New token; the old link answers 404 from now on. */
    @PostMapping("/{id}/share/rotate")
    public Map<String, Object> rotateShare(@PathVariable Long id, Authentication auth) {
        return share(campaignService.rotateShareToken(id, CurrentUser.from(auth)));
    }

    /** Stop accepting responses (the link answers 410). */
    @PostMapping("/{id}/share/close")
    public Map<String, Object> closeShare(@PathVariable Long id, Authentication auth) {
        return share(campaignService.setOpen(id, false, CurrentUser.from(auth)));
    }

    @PostMapping("/{id}/share/open")
    public Map<String, Object> openShare(@PathVariable Long id, Authentication auth) {
        return share(campaignService.setOpen(id, true, CurrentUser.from(auth)));
    }

    @GetMapping("/{id}/results")
    public CampaignResultsDTO results(@PathVariable Long id, Authentication auth) {
        return campaignService.getResults(id, CurrentUser.from(auth));
    }

    private static Map<String, Object> share(CampaignDTO c) {
        return Map.of(
                "token", c.getShareToken(),
                "url", c.getShareUrl(),
                "open", c.isAcceptingResponses(),
                "requireLogin", c.isRequireLogin());
    }

    @org.springframework.web.bind.annotation.ExceptionHandler(com.example.questionnaire.survey.SurveyValidationException.class)
    public ResponseEntity<java.util.Map<String, Object>> invalidSurvey(com.example.questionnaire.survey.SurveyValidationException e) {
        return ResponseEntity.badRequest().body(java.util.Map.of("message", e.getMessage(), "errors", e.problems()));
    }
}
