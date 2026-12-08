package com.example.questionnaire.labelhive;

import com.example.questionnaire.dto.UserResponseDTO;
import com.example.questionnaire.service.UserResponseService;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class LabelRoundTripTest extends LabelingFlowBase {

    @Autowired UserResponseService userResponses;

    LabelingRun started(String... texts) throws Exception {
        long id = openCampaignWith(texts);
        return labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0);
    }

    String ext(String text) {
        return HIVE.units.get(41L).entrySet().stream().filter(e -> e.getValue().path("payload").path("text").asText().equals(text))
                .map(Map.Entry::getKey).findFirst().orElseThrow();
    }

    String submissionOf(LabelingRun run, String text) {
        return jdbc.queryForObject("select submission_id from user_responses where text_response = ? and campaign_id = ?", String.class, text, run.getCampaignId());
    }

    @Test
    void pullStoresOneLabelPerResponseMappedBackThroughTheExternalId() throws Exception {
        LabelingRun run = started("Great lunch", "Too cold", "Fine");
        HIVE.label(41, ext("Great lunch"), "{\"choice\":\"positive\"}", 1.0, 3);
        HIVE.label(41, ext("Too cold"), "{\"choice\":\"negative\"}", 0.67, 3);

        LabelingRun after = labeling.pull(run.getId(), OWNER_USER);

        List<ResponseLabel> stored = labels.findByRunId(run.getId());
        assertThat(stored).hasSize(2).allMatch(l -> l.getStatus() == ResponseLabel.Status.PARTIAL);
        ResponseLabel great = stored.stream().filter(l -> l.getSubmissionId().equals(submissionOf(run, "Great lunch"))).findFirst().orElseThrow();
        assertThat(great.getLabelText()).isEqualTo("positive");
        assertThat(great.getAgreement()).isEqualTo(1.0);
        assertThat(great.getJudgments()).isEqualTo(3);
        assertThat(great.getQuestion()).isEqualTo("why");
        assertThat(after.getState()).isEqualTo(LabelingRun.State.RUNNING);
        assertThat(after.getLabeledCount()).isEqualTo(2);
        assertThat(after.getLastPulledAt()).isNotNull();
    }

    @Test
    void completionMakesTheLabelsFinalAndTheRunCompleted() throws Exception {
        LabelingRun run = started("Great lunch", "Too cold");
        HIVE.label(41, ext("Great lunch"), "{\"choice\":\"positive\"}", 1.0, 3);
        HIVE.label(41, ext("Too cold"), "{\"choice\":\"negative\"}", 1.0, 3);
        labeling.pull(run.getId(), OWNER_USER);
        assertThat(labels.findByRunId(run.getId())).allMatch(l -> l.getStatus() == ResponseLabel.Status.PARTIAL);

        HIVE.complete(41);
        LabelingRun done = labeling.pull(run.getId(), OWNER_USER);

        assertThat(done.getState()).isEqualTo(LabelingRun.State.COMPLETED);
        assertThat(done.getMeanAgreement()).isEqualTo(0.8);
        assertThat(labels.findByRunId(run.getId())).hasSize(2).allMatch(l -> l.getStatus() == ResponseLabel.Status.FINAL);
    }

    @Test
    void pullingAgainIsIdempotentAndKeepsTheWarehouseMarker() throws Exception {
        LabelingRun run = started("Great lunch");
        HIVE.label(41, ext("Great lunch"), "{\"choice\":\"positive\"}", 1.0, 3);
        HIVE.complete(41);
        labeling.pull(run.getId(), OWNER_USER);
        ResponseLabel l = labels.findByRunId(run.getId()).get(0);
        l.setWarehouseSyncedAt(java.time.LocalDateTime.now());
        labels.save(l);

        labeling.pull(run.getId(), OWNER_USER);
        labeling.pull(run.getId(), OWNER_USER);

        List<ResponseLabel> again = labels.findByRunId(run.getId());
        assertThat(again).hasSize(1);
        assertThat(again.get(0).getWarehouseSyncedAt()).isNotNull();   // unchanged label: not queued for the warehouse again
        // a changed label is queued again
        HIVE.label(41, ext("Great lunch"), "{\"choice\":\"mixed\"}", 0.5, 4);
        labeling.pullRun(run.getId());
        ResponseLabel changed = labels.findByRunId(run.getId()).get(0);
        assertThat(changed.getLabelText()).isEqualTo("mixed");
        assertThat(changed.getWarehouseSyncedAt()).isNull();
    }

    @Test
    void unknownExternalIdsAreIgnored() throws Exception {
        LabelingRun run = started("Great lunch");
        var stranger = json.createObjectNode();
        stranger.putObject("payload").put("text", "someone else's item");
        HIVE.units.get(41L).put("lbl-stranger", stranger);
        HIVE.label(41, "lbl-stranger", "{\"choice\":\"positive\"}", 1.0, 3);
        HIVE.label(41, ext("Great lunch"), "{\"choice\":\"neutral\"}", 1.0, 3);

        labeling.pull(run.getId(), OWNER_USER);

        assertThat(labels.findByRunId(run.getId())).hasSize(1);
    }

    @Test
    void labelsAppearPerResponseInTheApiTheServiceAndTheResultsView() throws Exception {
        LabelingRun run = started("Great lunch", "Too cold");
        HIVE.label(41, ext("Great lunch"), "{\"choice\":\"positive\"}", 1.0, 3);
        labeling.pull(run.getId(), OWNER_USER);

        String user = jdbc.queryForObject("select user_id from user_responses where text_response = 'Great lunch'", String.class);
        List<UserResponseDTO> dtos = userResponses.getUserResponses(user);
        UserResponseDTO why = dtos.stream().filter(d -> "why".equals(d.getQuestion())).findFirst().orElseThrow();
        assertThat(why.getLabels()).hasSize(1);
        assertThat(why.getLabels().get(0).label()).isEqualTo("positive");
        assertThat(why.getLabels().get(0).status()).isEqualTo("PARTIAL");
        assertThat(dtos.stream().filter(d -> "pizza".equals(d.getQuestion())).findFirst().orElseThrow().getLabels()).isEmpty();

        var view = labeling.labeledAnswers(run.getCampaignId(), OWNER_USER);
        assertThat(view.get("why")).hasSize(1);
        assertThat(view.get("why").get(0).text()).isEqualTo("Great lunch");
        assertThat(view.get("why").get(0).label()).isEqualTo("positive");

        JsonNode api = body(mvc.perform(get("/api/campaigns/" + run.getCampaignId() + "/labels").with(CREATOR)).andExpect(status().isOk()));
        assertThat(api.get("why").get(0).get("label").asText()).isEqualTo("positive");
        JsonNode runs = body(mvc.perform(get("/api/campaigns/" + run.getCampaignId() + "/labeling-runs").with(CREATOR)).andExpect(status().isOk()));
        assertThat(runs.get(0).get("state").asText()).isEqualTo("RUNNING");
        assertThat(runs.get(0).has("labelhiveJobId")).isTrue();
    }

    @Test
    void multiChoiceAndGoldOutcomesAreStored() throws Exception {
        long id = openCampaignWith("Price and service were bad");
        String sid = submissionIds(id).get(0);
        var gold = List.of(new LabelingRunService.GoldInput(sid, null, json.readTree("{\"choices\":[\"price\"]}")));
        LabelingRun run = labeling.create(id, new LabelingRunService.CreateRequest(List.of("why"), LabelPreset.TOPIC, List.of("price", "service"),
                null, 3, gold, null, null), OWNER_USER).get(0);
        HIVE.label(41, HIVE.units.get(41L).keySet().iterator().next(), "{\"choices\":[\"service\",\"price\"]}", 0.9, 3);
        labeling.pull(run.getId(), OWNER_USER);
        ResponseLabel l = labels.findByRunId(run.getId()).get(0);
        assertThat(l.getLabelText()).isEqualTo("price,service");
        assertThat(l.isGold()).isTrue();
        assertThat(l.getGoldCorrect()).isFalse();
        assertThat(runs.findById(run.getId()).orElseThrow().getGoldAccuracy()).isEqualTo(0.75);
    }

    @Test
    void aFailingPullKeepsTheRunRunningAndRecordsAnErrorWithoutTheToken() throws Exception {
        LabelingRun run = started("Great lunch");
        HIVE.failPath = "/results";
        HIVE.failures = 100;
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> labeling.pull(run.getId(), OWNER_USER)).hasMessageContaining("502");
        LabelingRun r = runs.findById(run.getId()).orElseThrow();
        assertThat(r.getState()).isEqualTo(LabelingRun.State.RUNNING);
        assertThat(r.getLastError()).contains("503").doesNotContain(FakeLabelHive.TOKEN);
        HIVE.failures = 0;
        assertThat(labeling.pullAll()).isEqualTo(1);
        assertThat(runs.findById(run.getId()).orElseThrow().getLastError()).isNull();
    }
}
