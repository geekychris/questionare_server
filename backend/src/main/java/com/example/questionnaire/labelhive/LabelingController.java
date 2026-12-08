package com.example.questionnaire.labelhive;

import com.example.questionnaire.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Labelling runs of a campaign (docs/LABELING.md). Admin or creator role (the /api rule), and then only the campaign's
 * owner or an admin: every call goes through {@code CampaignService.load}. Respondents have no access.
 */
@RestController
public class LabelingController {

    private final LabelingRunService service;

    public LabelingController(LabelingRunService service) {
        this.service = service;
    }

    @PostMapping("/api/campaigns/{id}/labeling-runs")
    public List<Map<String, Object>> create(@PathVariable Long id, @RequestBody LabelingRunService.CreateRequest req, Authentication auth) {
        return service.create(id, req, CurrentUser.from(auth)).stream().map(LabelingController::view).toList();
    }

    @GetMapping("/api/campaigns/{id}/labeling-runs")
    public List<Map<String, Object>> list(@PathVariable Long id, Authentication auth) {
        return service.list(id, CurrentUser.from(auth)).stream().map(LabelingController::view).toList();
    }

    @GetMapping("/api/campaigns/{id}/labels")
    public Map<String, List<LabelingRunService.LabeledAnswer>> labels(@PathVariable Long id, Authentication auth) {
        return service.labeledAnswers(id, CurrentUser.from(auth));
    }

    @GetMapping("/api/labeling-runs/{runId}")
    public Map<String, Object> get(@PathVariable Long runId, Authentication auth) {
        return view(service.get(runId, CurrentUser.from(auth)));
    }

    @PostMapping("/api/labeling-runs/{runId}/pull")
    public Map<String, Object> pull(@PathVariable Long runId, Authentication auth) {
        return view(service.pull(runId, CurrentUser.from(auth)));
    }

    @PostMapping("/api/labeling-runs/{runId}/retry")
    public Map<String, Object> retry(@PathVariable Long runId, Authentication auth) {
        return view(service.retry(runId, CurrentUser.from(auth)));
    }

    @PostMapping("/api/labeling-runs/{runId}/push-new")
    public Map<String, Object> pushNew(@PathVariable Long runId, Authentication auth) {
        return view(service.pushNew(runId, CurrentUser.from(auth)));
    }

    @ExceptionHandler(DuplicateRunException.class)
    public ResponseEntity<Map<String, Object>> duplicate(DuplicateRunException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", e.getReason());
        body.put("existingRunId", e.getExistingRunId());
        body.put("existingRuns", e.getExistingRuns());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }

    static Map<String, Object> view(LabelingRun r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("campaignId", r.getCampaignId());
        m.put("batchId", r.getBatchId());
        m.put("question", r.getQuestion());
        m.put("preset", r.getPreset());
        m.put("templateType", r.getTemplateType());
        m.put("labels", r.labelList());
        m.put("instructions", r.getInstructions());
        m.put("judgmentsPerItem", r.getJudgmentsPerItem());
        m.put("goldCount", r.getGoldCount());
        m.put("redact", r.isRedact());
        m.put("attributesAllowed", r.isAttributesAllowed());
        m.put("attributeKeys", r.attributeKeyList());
        m.put("allowedBy", r.getAllowedBy());
        m.put("allowedAt", r.getAllowedAt());
        m.put("labelhiveJobId", r.getLabelhiveJobId());
        m.put("state", r.getState());
        m.put("itemCount", r.getItemCount());
        m.put("pushedCount", r.getPushedCount());
        m.put("completedCount", r.getCompletedCount());
        m.put("labeledCount", r.getLabeledCount());
        m.put("meanAgreement", r.getMeanAgreement());
        m.put("goldAccuracy", r.getGoldAccuracy());
        m.put("lastError", r.getLastError());
        m.put("createdAt", r.getCreatedAt());
        m.put("lastPulledAt", r.getLastPulledAt());
        return m;
    }
}
