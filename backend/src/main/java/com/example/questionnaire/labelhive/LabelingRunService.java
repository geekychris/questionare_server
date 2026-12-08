package com.example.questionnaire.labelhive;

import com.example.questionnaire.events.Pseudonymizer;
import com.example.questionnaire.lists.RecipientListService;
import com.example.questionnaire.lists.SuppressionService;
import com.example.questionnaire.model.Campaign;
import com.example.questionnaire.model.CampaignRecipient;
import com.example.questionnaire.model.Question;
import com.example.questionnaire.model.UserResponse;
import com.example.questionnaire.repository.CampaignRecipientRepository;
import com.example.questionnaire.repository.UserResponseRepository;
import com.example.questionnaire.security.CurrentUser;
import com.example.questionnaire.service.CampaignService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Sends the text answers of a campaign to LabelHive as labelling jobs and brings the labels back.
 * One job per (campaign, question): a {@link LabelingRun}. Only what {@link LabelItemBuilder} allows leaves the app,
 * under a pseudonymous item id; the mapping back to the submission stays here. All access goes through
 * {@code CampaignService.load}: the campaign's owner or an admin, nobody else.
 *
 * State: DRAFT, then PUSHING while the job and items are sent, RUNNING once they are (re-pushing is idempotent, so a
 * FAILED run can be retried), COMPLETED when every non-gold item has its judgments and the final labels are stored.
 */
@Service
public class LabelingRunService {

    private static final Logger log = LoggerFactory.getLogger(LabelingRunService.class);
    static final int MAX_GOLD = 50;
    static final int MAX_QUESTIONS = 10;

    /** A gold example: a response of this campaign ({@code submissionId}) or typed {@code text}, and the expected answer. */
    public record GoldInput(String submissionId, String text, JsonNode answer) {
    }

    public record CreateRequest(List<String> questions, LabelPreset preset, List<String> labels, String instructions,
                                Integer judgmentsPerItem, List<GoldInput> gold, Boolean redact, List<String> attributeKeys) {
    }

    /** One answer with its label, for the results page. */
    public record LabeledAnswer(String submissionId, String text, String label, Double agreement, String status,
                                boolean gold, Boolean goldCorrect) {
    }

    private final LabelHiveProperties props;
    private final LabelHiveClient client;
    private final Pseudonymizer pseudonyms;
    private final CampaignService campaigns;
    private final LabelingRunRepository runs;
    private final LabelingItemRepository items;
    private final ResponseLabelRepository labels;
    private final UserResponseRepository responses;
    private final CampaignRecipientRepository recipients;
    private final SuppressionService suppression;
    private final TransactionTemplate tx;
    private final TransactionTemplate readOnly;
    private final ObjectMapper json = new ObjectMapper();

    public LabelingRunService(LabelHiveProperties props, LabelHiveClient client, Pseudonymizer pseudonyms, CampaignService campaigns,
                              LabelingRunRepository runs, LabelingItemRepository items, ResponseLabelRepository labels,
                              UserResponseRepository responses, CampaignRecipientRepository recipients,
                              SuppressionService suppression, PlatformTransactionManager txm) {
        this.props = props;
        this.client = client;
        this.pseudonyms = pseudonyms;
        this.campaigns = campaigns;
        this.runs = runs;
        this.items = items;
        this.labels = labels;
        this.responses = responses;
        this.recipients = recipients;
        this.suppression = suppression;
        this.tx = new TransactionTemplate(txm);
        this.readOnly = new TransactionTemplate(txm);
        this.readOnly.setReadOnly(true);
    }

    public boolean enabled() {
        return props.ready();
    }

    // ---- create

    /** Creates one run per question and pushes each to LabelHive. A run that fails to push is returned FAILED, retryable. */
    public List<LabelingRun> create(Long campaignId, CreateRequest req, CurrentUser user) {
        if (!props.isEnabled()) {
            throw bad("The LabelHive integration is switched off (app.labelhive.enabled)");
        }
        if (!props.ready()) {
            throw bad("LabelHive is not configured: set app.labelhive.base-url and a service token");
        }
        if (!pseudonyms.configured()) {
            throw bad("The pseudonym salt is not set (WAREHOUSE_PSEUDONYM_SALT): labelling needs it to hide response ids");
        }
        if (req == null || req.preset() == null) {
            throw bad("preset is required: SENTIMENT, TOPIC, SPAN or SUMMARY");
        }
        if (req.questions() == null || req.questions().isEmpty() || req.questions().size() > MAX_QUESTIONS) {
            throw bad("pick between 1 and " + MAX_QUESTIONS + " questions");
        }
        int judgments = req.judgmentsPerItem() == null ? 3 : req.judgmentsPerItem();
        if (judgments < 1 || judgments > 20) {
            throw bad("judgmentsPerItem must be between 1 and 20");
        }
        List<GoldInput> gold = req.gold() == null ? List.of() : req.gold();
        if (gold.size() > MAX_GOLD) {
            throw bad("at most " + MAX_GOLD + " gold items");
        }
        List<String> attributeKeys = req.attributeKeys() == null ? List.of()
                : req.attributeKeys().stream().map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
        List<String> presetLabels;
        try {
            req.preset().config(req.labels());
            presetLabels = req.preset().effectiveLabels(req.labels());
        } catch (IllegalArgumentException e) {
            throw bad(e.getMessage());
        }
        for (GoldInput g : gold) {
            if (g != null && g.answer() != null && !g.answer().isNull()) {
                try {
                    req.preset().validateAnswer(presetLabels, g.answer());
                } catch (IllegalArgumentException e) {
                    throw bad("gold answer " + g.answer() + " does not fit " + req.preset().name().toLowerCase(Locale.ROOT) + " labelling: " + e.getMessage());
                }
            }
        }
        String batch = UUID.randomUUID().toString();

        List<Long> ids = tx.execute(st -> {
            Campaign c = campaigns.load(campaignId, user);
            if (!attributeKeys.isEmpty()) {
                if (!c.isCarryAttributes()) {
                    throw bad("This campaign does not carry recipient attributes, so none can be sent");
                }
                for (String k : attributeKeys) {
                    if (!LabelItemBuilder.allowedAttributeKey(k)) {
                        throw bad("'" + k + "' identifies a person and is never sent to LabelHive");
                    }
                }
            }
            Map<String, Question> byName = new LinkedHashMap<>();
            for (Question q : c.getSurveyVersion().questions()) {
                byName.put(q.getMachineName(), q);
            }
            List<UserResponse> all = responses.findByCampaign_Id(campaignId);
            Map<String, Long> dups = new LinkedHashMap<>();
            for (String name : req.questions()) {
                runs.findByCampaignIdAndQuestion(campaignId, name).stream().findFirst().ifPresent(r -> dups.put(name, r.getId()));
            }
            if (!dups.isEmpty()) {
                throw new DuplicateRunException(dups);
            }
            List<Long> created = new ArrayList<>();
            for (String name : req.questions()) {
                Question q = byName.get(name);
                if (q == null || !q.questionType().isText()) {
                    throw bad("'" + name + "' is not a text question of this campaign");
                }
                Map<String, String> text = eligibleText(all, name);
                if (text.isEmpty()) {
                    throw bad("There are no answers to '" + name + "' yet");
                }
                Map<String, JsonNode> goldBySubmission = new LinkedHashMap<>();
                List<GoldInput> typed = new ArrayList<>();
                for (GoldInput g : gold) {
                    if (g.answer() == null || g.answer().isNull()) {
                        throw bad("every gold item needs the expected answer");
                    }
                    if (g.submissionId() != null && !g.submissionId().isBlank()) {
                        if (!text.containsKey(g.submissionId())) {
                            throw bad("gold response " + g.submissionId() + " has no answer to '" + name + "'");
                        }
                        goldBySubmission.put(g.submissionId(), g.answer());
                    } else if (g.text() != null && !g.text().isBlank()) {
                        typed.add(g);
                    } else {
                        throw bad("a gold item needs a response id or some text");
                    }
                }
                LabelingRun run = new LabelingRun();
                run.setCampaignId(campaignId);
                run.setBatchId(batch);
                run.setQuestion(name);
                run.setPreset(req.preset());
                run.setTemplateType(req.preset().templateType());
                run.setLabels(LabelingRun.joinLabels(presetLabels));
                run.setInstructions(blankToNull(req.instructions()));
                run.setJudgmentsPerItem(judgments);
                run.setGoldCount(goldBySubmission.size() + typed.size());
                run.setRedact(req.redact() == null || req.redact());
                run.setCreatedBy(user.id());
                if (!attributeKeys.isEmpty()) {
                    run.setAttributesAllowed(true);
                    run.setAttributeKeys(String.join(",", attributeKeys));
                    run.setAllowedBy(user.id());
                    run.setAllowedAt(LocalDateTime.now());
                }
                run.setState(LabelingRun.State.PUSHING);
                run = runs.save(run);
                for (String sid : text.keySet()) {
                    LabelingItem it = new LabelingItem();
                    it.setRunId(run.getId());
                    it.setSubmissionId(sid);
                    it.setExternalId(pseudonyms.item(campaignId, sid, name));
                    JsonNode g = goldBySubmission.get(sid);
                    if (g != null) {
                        it.setGold(true);
                        it.setGoldAnswer(g.toString());
                    }
                    items.save(it);
                }
                for (GoldInput g : typed) {
                    LabelingItem it = new LabelingItem();
                    it.setRunId(run.getId());
                    it.setExternalId("lbl-g" + UUID.randomUUID().toString().replace("-", "").substring(0, 24));
                    it.setGold(true);
                    it.setGoldAnswer(g.answer().toString());
                    it.setGoldText(g.text());
                    items.save(it);
                }
                run.setItemCount(text.size() + typed.size());
                runs.save(run);
                created.add(run.getId());
            }
            return created;
        });

        List<LabelingRun> out = new ArrayList<>();
        for (Long id : ids) {
            out.add(push(id));
        }
        return out;
    }

    // ---- push

    /** Retry a run that failed to push. */
    public LabelingRun retry(Long runId, CurrentUser user) {
        LabelingRun r = get(runId, user);
        if (r.getState() != LabelingRun.State.FAILED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only a failed run can be retried");
        }
        return push(runId);
    }

    /** Sends the answers not yet sent (new ones included) to an existing run. Not while a push is under way. */
    public LabelingRun pushNew(Long runId, CurrentUser user) {
        LabelingRun r = get(runId, user);
        if (r.getState() == LabelingRun.State.PUSHING || r.getState() == LabelingRun.State.DRAFT) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The run is being sent; try again in a moment");
        }
        tx.executeWithoutResult(st -> {
            LabelingRun run = runs.findById(runId).orElseThrow();
            List<UserResponse> all = responses.findByCampaign_Id(run.getCampaignId());
            Map<String, String> text = eligibleText(all, run.getQuestion());
            List<LabelingItem> existing = items.findByRunId(runId);
            Set<String> have = existing.stream().map(LabelingItem::getSubmissionId).filter(Objects::nonNull).collect(Collectors.toSet());
            for (String sid : text.keySet()) {
                if (!have.contains(sid)) {
                    LabelingItem it = new LabelingItem();
                    it.setRunId(runId);
                    it.setSubmissionId(sid);
                    it.setExternalId(pseudonyms.item(run.getCampaignId(), sid, run.getQuestion()));
                    items.save(it);
                }
            }
            run.setItemCount(items.findByRunId(runId).size());
            runs.save(run);
        });
        return push(runId);
    }

    /** Creates the job when it does not exist yet, then pushes every item (idempotent by external id). */
    LabelingRun push(Long runId) {
        try {
            LabelingRun run = runs.findById(runId).orElseThrow();
            if (run.getLabelhiveJobId() == null) {
                Map<String, Object> job = new LinkedHashMap<>();
                String qName = run.getQuestion();
                job.put("name", "Survey " + run.getCampaignId() + " / " + qName + " (" + run.getPreset().name().toLowerCase(Locale.ROOT) + ")");
                job.put("description", describe(run));
                job.put("templateType", run.getTemplateType());
                job.put("templateConfig", run.getPreset().config(run.labelList()));
                job.put("minJudgments", run.getJudgmentsPerItem());
                long jobId = client.createJob(job);
                tx.executeWithoutResult(st -> {
                    LabelingRun r = runs.findById(runId).orElseThrow();
                    r.setLabelhiveJobId(jobId);
                    runs.save(r);
                });
            }
            List<Map<String, Object>> units = readOnly.execute(st -> buildUnits(runId));
            if (units.isEmpty()) {
                tx.executeWithoutResult(st -> {
                    LabelingRun r = runs.findById(runId).orElseThrow();
                    r.setPushedCount((int) items.findByRunId(runId).stream().filter(LabelingItem::isPushed).count());
                    if (r.getState() == LabelingRun.State.FAILED || r.getState() == LabelingRun.State.PUSHING) {
                        r.setState(LabelingRun.State.RUNNING);
                        r.setLastError(null);
                        runs.save(r);
                    }
                });
                return runs.findById(runId).orElseThrow();
            }
            Set<String> sent = units.stream().map(u -> String.valueOf(u.get("externalId"))).collect(Collectors.toSet());
            LabelingRun current = runs.findById(runId).orElseThrow();
            Map<String, Object> result = client.bulkImport(current.getLabelhiveJobId(), units);
            Set<String> rejected = new LinkedHashSet<>();
            List<String> messages = new ArrayList<>();
            if (result.get("errors") instanceof Iterable<?> errs) {
                for (Object e : errs) {
                    if (e instanceof JsonNode n) {
                        if (n.hasNonNull("externalId")) {
                            rejected.add(n.get("externalId").asText());
                        }
                        if (messages.size() < 3) {
                            messages.add(n.path("message").asText("rejected"));
                        }
                    }
                }
            }
            int locked = result.get("locked") instanceof Number num ? num.intValue() : 0;
            int errorCount = result.get("errors") instanceof com.fasterxml.jackson.databind.node.ArrayNode a ? a.size() : rejected.size();
            tx.executeWithoutResult(st -> {
                LabelingRun r = runs.findById(runId).orElseThrow();
                List<LabelingItem> its = items.findByRunId(runId);
                int ok = 0;
                for (LabelingItem i : its) {
                    if (sent.contains(i.getExternalId())) {
                        i.setPushed(!rejected.contains(i.getExternalId()));
                    }
                    if (i.isPushed()) {
                        ok++;
                    }
                }
                items.saveAll(its);
                r.setPushedCount(ok);
                if (errorCount == 0 && locked == 0) {
                    r.setState(LabelingRun.State.RUNNING);
                    r.setLastError(null);
                } else {
                    r.setState(LabelingRun.State.FAILED);
                    r.setLastError("LabelHive did not accept " + (errorCount + locked) + " of " + its.size() + " items"
                            + (messages.isEmpty() ? "" : ": " + String.join("; ", messages))
                            + (locked > 0 ? " (" + locked + " locked: already judged with different content)" : ""));
                }
                runs.save(r);
            });
        } catch (RuntimeException e) {
            log.warn("labelhive: run {} failed to push: {}", runId, e.toString());
            tx.executeWithoutResult(st -> runs.findById(runId).ifPresent(r -> {
                r.setState(LabelingRun.State.FAILED);
                r.setLastError(safe(e));
                runs.save(r);
            }));
        }
        return runs.findById(runId).orElseThrow();
    }

    private static String describe(LabelingRun run) {
        String base = switch (run.getPreset()) {
            case SENTIMENT -> "Choose the sentiment of the answer.";
            case TOPIC -> "Pick every topic the answer is about.";
            case SPAN -> "Highlight the part of the answer that mentions: " + String.join(", ", run.labelList()) + ".";
            case SUMMARY -> "Write a one-sentence summary of the answer.";
        };
        return run.getInstructions() == null ? base : base + "\n\n" + run.getInstructions();
    }

    /** The units to send: built only by {@link LabelItemBuilder}. */
    private List<Map<String, Object>> buildUnits(Long runId) {
        LabelingRun run = runs.findById(runId).orElseThrow();
        Campaign c = campaigns.loadUnchecked(run.getCampaignId());
        String questionText = c.getSurveyVersion().questions().stream()
                .filter(q -> run.getQuestion().equals(q.getMachineName())).map(Question::getText).findFirst().orElse("");
        List<UserResponse> all = responses.findByCampaign_Id(run.getCampaignId());
        Map<String, String> text = eligibleText(all, run.getQuestion());
        Map<String, Long> recipientBySubmission = new HashMap<>();
        if (run.isAttributesAllowed()) {
            for (UserResponse r : all) {
                if (r.getRecipientId() != null && r.getSubmissionId() != null) {
                    recipientBySubmission.putIfAbsent(r.getSubmissionId(), r.getRecipientId());
                }
            }
        }
        List<Map<String, Object>> units = new ArrayList<>();
        for (LabelingItem it : items.findByRunId(runId)) {
            if (it.isPushed()) {
                continue;
            }
            String body = it.getSubmissionId() == null ? it.getGoldText() : text.get(it.getSubmissionId());
            if (body == null) {
                continue;
            }
            Map<String, String> attrs = null;
            Long rid = it.getSubmissionId() == null ? null : recipientBySubmission.get(it.getSubmissionId());
            if (run.isAttributesAllowed() && rid != null && c.isCarryAttributes()) {
                attrs = recipients.findById(rid).map(CampaignRecipient::getAttributes).map(RecipientListService::readAttrs).orElse(null);
            }
            Object gold = null;
            if (it.getGoldAnswer() != null) {
                try {
                    gold = json.readTree(it.getGoldAnswer());
                } catch (JsonProcessingException e) {
                    throw new IllegalStateException("stored gold answer is not JSON");
                }
            }
            units.add(LabelItemBuilder.unit(it.getExternalId(),
                    LabelItemBuilder.payload(body, questionText, run.isRedact(), attrs, run.attributeKeyList()), gold));
        }
        return units;
    }

    // ---- pull

    /** Pulls the labels now (owner or admin). */
    public LabelingRun pull(Long runId, CurrentUser user) {
        LabelingRun r = get(runId, user);
        try {
            return pullRun(r.getId());
        } catch (LabelHiveException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "LabelHive: " + safe(e));
        }
    }

    /** Pulls every RUNNING run (the scheduler). One run's failure does not stop the others. */
    public int pullAll() {
        int n = 0;
        for (LabelingRun r : runs.findByStateIn(List.of(LabelingRun.State.RUNNING))) {
            try {
                pullRun(r.getId());
                n++;
            } catch (RuntimeException e) {
                log.warn("labelhive: pulling run {} failed, will retry: {}", r.getId(), e.toString());
            }
        }
        return n;
    }

    LabelingRun pullRun(Long runId) {
        LabelingRun run = runs.findById(runId).orElseThrow();
        if (run.getLabelhiveJobId() == null || run.getState() == LabelingRun.State.FAILED || run.getState() == LabelingRun.State.PUSHING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The run has not been sent to LabelHive yet");
        }
        JsonNode res;
        try {
            res = client.resultsAll(run.getLabelhiveJobId());
        } catch (LabelHiveException e) {
            tx.executeWithoutResult(st -> runs.findById(runId).ifPresent(r -> {
                r.setLastError(safe(e));
                runs.save(r);
            }));
            throw e;
        }
        return tx.execute(st -> store(runId, res));
    }

    private LabelingRun store(Long runId, JsonNode res) {
        LabelingRun run = runs.findById(runId).orElseThrow();
        boolean completed = res.path("summary").path("completed").asBoolean(false);
        ResponseLabel.Status status = completed ? ResponseLabel.Status.FINAL : ResponseLabel.Status.PARTIAL;
        Map<String, LabelingItem> byExt = items.findByRunId(runId).stream().collect(Collectors.toMap(LabelingItem::getExternalId, i -> i));
        Map<String, ResponseLabel> existing = labels.findByRunId(runId).stream().collect(Collectors.toMap(ResponseLabel::getSubmissionId, l -> l));
        int labeled = 0;
        for (JsonNode item : res.path("items")) {
            LabelingItem it = byExt.get(item.path("externalId").asText(""));
            JsonNode consensus = item.path("consensus");
            if (it == null || it.getSubmissionId() == null || consensus.isMissingNode() || consensus.isNull()) {
                continue;                       // unknown id (not ours), a typed gold example, or nothing to say yet
            }
            ResponseLabel l = existing.get(it.getSubmissionId());
            boolean fresh = l == null;
            if (fresh) {
                l = new ResponseLabel();
                l.setRunId(runId);
                l.setCampaignId(run.getCampaignId());
                l.setSubmissionId(it.getSubmissionId());
                l.setQuestion(run.getQuestion());
                l.setTemplateType(run.getTemplateType());
            }
            String labelJson = consensus.toString();
            String labelText = LabelPreset.display(consensus);
            Double agreement = item.hasNonNull("agreement") ? item.get("agreement").asDouble() : null;
            int judgments = item.path("judgmentCount").asInt();
            boolean gold = item.path("gold").asBoolean(false);
            Boolean goldCorrect = item.hasNonNull("goldCorrect") ? item.get("goldCorrect").asBoolean() : null;
            boolean changed = fresh || !labelJson.equals(l.getLabelJson()) || !Objects.equals(agreement, l.getAgreement())
                    || judgments != l.getJudgments() || gold != l.isGold() || !Objects.equals(goldCorrect, l.getGoldCorrect())
                    || status != l.getStatus();
            if (changed) {
                l.setLabelJson(labelJson);
                l.setLabelText(labelText);
                l.setAgreement(agreement);
                l.setJudgments(judgments);
                l.setGold(gold);
                l.setGoldCorrect(goldCorrect);
                l.setStatus(status);
                l.setLabeledAt(LocalDateTime.now());
                l.setWarehouseSyncedAt(null);     // changed: the warehouse gets it (again) on the next pass
                labels.save(l);
            }
            labeled++;
        }
        run.setLabeledCount(labeled);
        run.setCompletedCount(res.path("progress").path("completedNonGoldUnits").asInt());
        JsonNode agr = res.path("summary").path("meanAgreement");
        run.setMeanAgreement(agr.isNumber() ? agr.asDouble() : null);
        JsonNode acc = res.path("summary").path("goldAccuracy");
        run.setGoldAccuracy(acc.isNumber() ? acc.asDouble() : null);
        run.setLastPulledAt(LocalDateTime.now());
        run.setLastError(null);
        if (completed) {
            run.setState(LabelingRun.State.COMPLETED);
        }
        return runs.save(run);
    }

    // ---- read

    public LabelingRun get(Long runId, CurrentUser user) {
        LabelingRun r = runs.findById(runId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Labelling run not found"));
        campaigns.load(r.getCampaignId(), user);      // owner or admin, else 404
        return r;
    }

    public List<LabelingRun> list(Long campaignId, CurrentUser user) {
        campaigns.load(campaignId, user);
        return runs.findByCampaignIdOrderByIdDesc(campaignId);
    }

    /** question machine name to the answers with their labels (the owner's results page). */
    public Map<String, List<LabeledAnswer>> labeledAnswers(Long campaignId, CurrentUser user) {
        campaigns.load(campaignId, user);
        return readOnly.execute(st -> {
            Map<String, ResponseLabel> latest = new HashMap<>();
            for (ResponseLabel l : labels.findByCampaignId(campaignId)) {
                ResponseLabel cur = latest.get(l.getQuestion() + "|" + l.getSubmissionId());
                if (cur == null || cur.getRunId() < l.getRunId()) {
                    latest.put(l.getQuestion() + "|" + l.getSubmissionId(), l);
                }
            }
            Map<String, List<LabeledAnswer>> out = new LinkedHashMap<>();
            for (UserResponse r : responses.findByCampaign_Id(campaignId)) {
                String q = r.getQuestion().getMachineName();
                ResponseLabel l = latest.get(q + "|" + r.getSubmissionId());
                if (l != null && r.getTextResponse() != null) {
                    out.computeIfAbsent(q, k -> new ArrayList<>()).add(new LabeledAnswer(r.getSubmissionId(), r.getTextResponse(),
                            l.getLabelText(), l.getAgreement(), l.getStatus().name(), l.isGold(), l.getGoldCorrect()));
                }
            }
            return out;
        });
    }

    // ---- helpers

    /** Submitted text answers to the question, minus those of recipients who opted out or are on the suppression list. */
    private Map<String, String> eligibleText(List<UserResponse> all, String question) {
        Set<Long> rids = new HashSet<>();
        for (UserResponse r : all) {
            if (r.getRecipientId() != null && question.equals(r.getQuestion().getMachineName())) {
                rids.add(r.getRecipientId());
            }
        }
        Set<Long> excluded = new HashSet<>();
        if (!rids.isEmpty()) {
            List<CampaignRecipient> rec = recipients.findAllById(rids);
            Set<String> suppressed = suppression.suppressedAmong(rec.stream().map(CampaignRecipient::getEmail).filter(Objects::nonNull).toList());
            for (CampaignRecipient c : rec) {
                if (c.getStatus() == CampaignRecipient.Status.OPTED_OUT
                        || (c.getEmail() != null && suppressed.contains(SuppressionService.key(c.getEmail())))) {
                    excluded.add(c.getId());
                }
            }
        }
        Map<String, String> text = new LinkedHashMap<>();
        for (UserResponse r : all) {
            if (r.getSubmissionId() != null && r.getTextResponse() != null && !r.getTextResponse().isBlank()
                    && r.getSelectedOption() == null && question.equals(r.getQuestion().getMachineName())
                    && (r.getRecipientId() == null || !excluded.contains(r.getRecipientId()))) {
                text.putIfAbsent(r.getSubmissionId(), r.getTextResponse());
            }
        }
        return text;
    }

    /** An error text for the run and the user: shortened, without the token. */
    String safe(Throwable e) {
        String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        String t = props.resolvedToken();
        if (!t.isEmpty()) {
            m = m.replace(t, "***");
        }
        return m.length() > 400 ? m.substring(0, 400) : m;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }
}
