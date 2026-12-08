package com.example.questionnaire.labelhive;

import com.example.questionnaire.support.TestData;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LabelingRunCreationTest extends LabelingFlowBase {

    @Test
    void sentimentIsASingleChoiceJobWithOneItemPerResponse() throws Exception {
        long id = openCampaignWith("Great lunch", "Too cold", "Fine");
        var req = new LabelingRunService.CreateRequest(List.of("why"), LabelPreset.SENTIMENT, null, "Judge the tone, not the topic.", 5, null, null, null);
        List<LabelingRun> created = labeling.create(id, req, OWNER_USER);

        assertThat(created).hasSize(1);
        LabelingRun run = created.get(0);
        assertThat(run.getState()).isEqualTo(LabelingRun.State.RUNNING);
        assertThat(run.getLabelhiveJobId()).isEqualTo(41);
        JsonNode job = HIVE.jobs.get(41L);
        assertThat(job.get("templateType").asText()).isEqualTo("MULTIPLE_CHOICE");
        assertThat(job.get("templateConfig").get("choices")).extracting(JsonNode::asText).containsExactly("positive", "neutral", "negative", "mixed");
        assertThat(job.get("templateConfig").has("allowMultiple")).isFalse();
        assertThat(job.get("minJudgments").asInt()).isEqualTo(5);
        assertThat(job.get("description").asText()).contains("Judge the tone, not the topic.");
        assertThat(HIVE.units.get(41L)).hasSize(3);
        assertThat(items.findByRunId(run.getId())).hasSize(3).allMatch(LabelingItem::isPushed);
    }

    @Test
    void topicOnTwoQuestionsMakesTwoMultiLabelJobs() throws Exception {
        String twoText = """
                {"title":"Two","intro":"d","sections":[{"title":null,"questions":[
                  {"qid":"liked","type":"SHORT_TEXT","text":"What did you like?","required":false},
                  {"qid":"improve","type":"LONG_TEXT","text":"What should we improve?","required":false}]}]}""";
        long survey = api.publishedSurvey(CREATOR, twoText);
        JsonNode c = api.campaign(CREATOR, survey, null);
        String token = c.get("shareToken").asText();
        JsonNode form = api.form(token);
        JsonNode qs = form.get("sections").get(0).get("questions");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/r/" + token + "/responses").header("X-Respondent", "1")
                .contentType("application/json").content("{\"answers\":[{\"questionId\":" + qs.get(0).get("id") + ",\"text\":\"price\"},{\"questionId\":"
                        + qs.get(1).get("id") + ",\"text\":\"service\"}]}")).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated());

        List<LabelingRun> created = labeling.create(c.get("id").asLong(), request(LabelPreset.TOPIC, "what_did_you_like", "what_should_we_improve"), OWNER_USER);

        assertThat(created).hasSize(2);
        assertThat(created.get(0).getBatchId()).isEqualTo(created.get(1).getBatchId());
        assertThat(HIVE.jobs).hasSize(2);
        HIVE.jobs.values().forEach(job -> {
            assertThat(job.get("templateType").asText()).isEqualTo("MULTIPLE_CHOICE");
            assertThat(job.get("templateConfig").get("allowMultiple").asBoolean()).isTrue();
            assertThat(job.get("templateConfig").get("choices")).extracting(JsonNode::asText).containsExactly("price", "service");
        });
        assertThat(created.stream().map(LabelingRun::getQuestion)).containsExactly("what_did_you_like", "what_should_we_improve");
    }

    @Test
    void spanAndSummaryPresets() throws Exception {
        long id = openCampaignWith("The delivery was slow");
        labeling.create(id, new LabelingRunService.CreateRequest(List.of("why"), LabelPreset.SPAN, List.of("delivery"), null, 2, null, null, null), OWNER_USER);
        labeling.create(openCampaignWith("The delivery was slow"), request(LabelPreset.SUMMARY, "why"), OWNER_USER);
        JsonNode span = HIVE.jobs.get(41L);
        JsonNode summary = HIVE.jobs.get(42L);
        assertThat(span.get("templateType").asText()).isEqualTo("SPAN_ANNOTATION");
        assertThat(span.get("templateConfig").get("labels")).extracting(JsonNode::asText).containsExactly("delivery");
        assertThat(summary.get("templateType").asText()).isEqualTo("FREE_TEXT");
    }

    @Test
    void goldItemsAreSentWithTheirAnswersAndTypedExamplesAreNotResponses() throws Exception {
        long id = openCampaignWith("Great lunch", "Too cold");
        String first = submissionIds(id).get(0);
        var gold = List.of(
                new LabelingRunService.GoldInput(first, null, json.readTree("{\"choice\":\"positive\"}")),
                new LabelingRunService.GoldInput(null, "Awful, never again", json.readTree("{\"choice\":\"negative\"}")));
        var req = new LabelingRunService.CreateRequest(List.of("why"), LabelPreset.SENTIMENT, null, null, 3, gold, null, null);
        LabelingRun run = labeling.create(id, req, OWNER_USER).get(0);

        assertThat(run.getGoldCount()).isEqualTo(2);
        var sent = HIVE.units.get(41L).values();
        assertThat(sent).hasSize(3);
        assertThat(sent.stream().filter(u -> u.hasNonNull("goldAnswer"))).hasSize(2);
        assertThat(items.findByRunId(run.getId()).stream().filter(i -> i.getSubmissionId() == null)).hasSize(1);
        assertThat(HIVE.allBodies()).contains("Awful, never again");
    }

    @Test
    void itemIdsArePseudonymsOfTheSubmissionNotTheSubmissionId() throws Exception {
        long id = openCampaignWith("Great lunch");
        labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER);
        String ext = HIVE.units.get(41L).keySet().iterator().next();
        assertThat(ext).startsWith("lbl-").doesNotContain(submissionIds(id).get(0));
        assertThat(items.findByRunId(runs.findAll().get(0).getId()).get(0).getExternalId()).isEqualTo(ext);
    }

    @Test
    void aFailedPushLeavesTheRunFailedAndRetryDoesNotDuplicateItems() throws Exception {
        long id = openCampaignWith("Great lunch", "Too cold");
        HIVE.failPath = "/units/bulk";
        HIVE.failures = 100;
        LabelingRun run = labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0);
        assertThat(run.getState()).isEqualTo(LabelingRun.State.FAILED);
        assertThat(run.getLastError()).contains("503").doesNotContain(FakeLabelHive.TOKEN);
        assertThat(run.getLabelhiveJobId()).isEqualTo(41);

        HIVE.failures = 0;
        LabelingRun again = labeling.retry(run.getId(), OWNER_USER);
        assertThat(again.getState()).isEqualTo(LabelingRun.State.RUNNING);
        assertThat(again.getLastError()).isNull();
        assertThat(HIVE.jobs).hasSize(1);                           // the job was not created twice
        assertThat(HIVE.units.get(41L)).hasSize(2);
        assertThat(items.findByRunId(run.getId())).hasSize(2);
        labeling.pull(run.getId(), OWNER_USER);                     // still works after a retry
    }

    @Test
    void integrationOffOrWithoutSaltIsRefusedWithAClearMessage() throws Exception {
        long id = openCampaignWith("Great lunch");
        LabelHiveProperties p = new LabelHiveProperties();
        var off = new LabelingRunService(p, null, com.example.questionnaire.events.Pseudonymizer.of("x"), null, runs, items, labels, null, null, null,
                new org.springframework.transaction.support.AbstractPlatformTransactionManager() {
                    protected Object doGetTransaction() { return new Object(); }
                    protected void doBegin(Object t, org.springframework.transaction.TransactionDefinition d) { }
                    protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus s) { }
                    protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus s) { }
                });
        assertThatThrownBy(() -> off.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("switched off");
        p.setEnabled(true);
        assertThatThrownBy(() -> off.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("not configured");
        p.setBaseUrl("http://x");
        p.setToken("lh_x");
        var noSalt = new LabelingRunService(p, null, com.example.questionnaire.events.Pseudonymizer.of(""), null, runs, items, labels, null, null, null, null);
        assertThatThrownBy(() -> noSalt.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("pseudonym salt");
        assertThat(HIVE.requests).isEmpty();
    }

    @Test
    void badRequestsAreRefusedBeforeAnythingIsSent() throws Exception {
        long id = openCampaignWith("Great lunch");
        assertThatThrownBy(() -> labeling.create(id, request(LabelPreset.SENTIMENT, "pizza"), OWNER_USER)).hasMessageContaining("not a text question");
        assertThatThrownBy(() -> labeling.create(id, request(LabelPreset.SENTIMENT, "nope"), OWNER_USER)).hasMessageContaining("not a text question");
        assertThatThrownBy(() -> labeling.create(id, new LabelingRunService.CreateRequest(List.of("why"), LabelPreset.TOPIC, List.of("one"), null, 3, null, null, null), OWNER_USER))
                .hasMessageContaining("two topics");
        assertThatThrownBy(() -> labeling.create(id, new LabelingRunService.CreateRequest(List.of("why"), LabelPreset.SENTIMENT, null, null, 0, null, null, null), OWNER_USER))
                .hasMessageContaining("judgmentsPerItem");
        assertThatThrownBy(() -> labeling.create(id, new LabelingRunService.CreateRequest(List.of(), LabelPreset.SENTIMENT, null, null, 3, null, null, null), OWNER_USER))
                .hasMessageContaining("pick between");
        assertThat(HIVE.requests).isEmpty();
        assertThat(runs.count()).isZero();
    }

    @Test
    void goldParserBuildsEachPresetsAnswerShape() {
        assertThat(GoldParser.parse(LabelPreset.SENTIMENT, "Great => Positive\n\nBad => negative")).hasSize(2);
        assertThat(GoldParser.parse(LabelPreset.SENTIMENT, "Great => Positive").get(0).answer().toString()).isEqualTo("{\"choice\":\"positive\"}");
        assertThat(GoldParser.parse(LabelPreset.TOPIC, "x => a, b").get(0).answer().toString()).isEqualTo("{\"choices\":[\"a\",\"b\"]}");
        assertThat(GoldParser.parse(LabelPreset.SPAN, "slow delivery => 0-4:delivery; 5-9:x").get(0).answer().get("spans")).hasSize(2);
        assertThat(GoldParser.parse(LabelPreset.SUMMARY, "long => short").get(0).answer().toString()).isEqualTo("{\"text\":\"short\"}");
        assertThatThrownBy(() -> GoldParser.parse(LabelPreset.SENTIMENT, "no arrow")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> GoldParser.parse(LabelPreset.SPAN, "t => nonsense")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unusedImportGuard() {
        assertThat(TestData.OWNER.id()).isEqualTo("pau_owner");
    }

    @Test
    void itemsLabelHiveRejectsOrLocksFailTheRunVisiblyAndAreNotMarkedPushed() throws Exception {
        long id = openCampaignWith("Great lunch", "Too cold");
        LabelingRun first = labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0);
        assertThat(first.getState()).isEqualTo(LabelingRun.State.RUNNING);
        HIVE.reset();

        long id2 = openCampaignWith("Slow", "Quick");
        String bad = com.example.questionnaire.events.Pseudonymizer.of("labeling-test-salt").item(id2, submissionIds(id2).get(0), "why");
        HIVE.rejectExternalIds.add(bad);
        LabelingRun run = labeling.create(id2, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0);

        assertThat(run.getState()).isEqualTo(LabelingRun.State.FAILED);
        assertThat(run.getLastError()).contains("did not accept 1 of 2 items").contains("goldAnswer");
        assertThat(run.getPushedCount()).isEqualTo(1);
        assertThat(items.findByRunId(run.getId())).filteredOn(LabelingItem::isPushed).hasSize(1);
        assertThat(items.findByRunId(run.getId())).filteredOn(i -> !i.isPushed()).extracting(LabelingItem::getExternalId).containsExactly(bad);

        HIVE.rejectExternalIds.clear();
        LabelingRun again = labeling.retry(run.getId(), OWNER_USER);
        assertThat(again.getState()).isEqualTo(LabelingRun.State.RUNNING);
        assertThat(again.getPushedCount()).isEqualTo(2);
    }

    @Test
    void lockedItemsAreReportedAndRunningRunsCannotBeRetried() throws Exception {
        long id = openCampaignWith("Great lunch");
        LabelingRun ok = labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0);
        assertThatThrownBy(() -> labeling.retry(ok.getId(), OWNER_USER)).isInstanceOf(ResponseStatusException.class);
        HIVE.reset();
        long id2 = openCampaignWith("Slow");
        String ext = com.example.questionnaire.events.Pseudonymizer.of("labeling-test-salt").item(id2, submissionIds(id2).get(0), "why");
        HIVE.lockExternalIds.add(ext);
        LabelingRun run = labeling.create(id2, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0);
        assertThat(run.getState()).isEqualTo(LabelingRun.State.FAILED);
        assertThat(run.getLastError()).contains("locked");
    }

    @Test
    void goldAnswersThatDoNotFitThePresetAreRefusedUpFrontWithNothingSent() throws Exception {
        long id = openCampaignWith("Great lunch");
        long before = runs.count();
        com.fasterxml.jackson.databind.ObjectMapper m = new com.fasterxml.jackson.databind.ObjectMapper();
        var badGold = new LabelingRunService.GoldInput(null, "lovely", m.readTree("{\"choice\":\"ecstatic\"}"));
        var req = new LabelingRunService.CreateRequest(List.of("why"), LabelPreset.SENTIMENT, null, null, 3, List.of(badGold), null, null);
        assertThatThrownBy(() -> labeling.create(id, req, OWNER_USER)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("does not fit sentiment");
        assertThat(HIVE.requests).isEmpty();
        assertThat(runs.count()).isEqualTo(before);
    }
}
