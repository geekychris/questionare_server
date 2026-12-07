package com.example.questionnaire.warehouse;

import com.example.questionnaire.events.EventOutbox;
import com.example.questionnaire.events.EventsFlowBase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A new survey version adds a question: nothing already in the warehouse changes and the new column simply appears. */
class WarehouseSchemaEvolutionTest extends EventsFlowBase {

    @Autowired DimensionSync dims;
    @Autowired ResponseSink sink;

    @Test
    void aVersionTwoQuestionLoadsAlongsideVersionOneWithoutTouchingIt() throws Exception {
        long survey = api.publishedSurvey(CREATOR, com.example.questionnaire.support.ApiHelper.LUNCH);
        String t1 = api.campaign(CREATOR, survey, null).get("shareToken").asText();
        submitOpen(t1, "v1 answer");

        InMemoryLake lake = new InMemoryLake();
        dims.sync(lake);
        sink.drain(lake, 10);
        String v1Response = lake.responses.keySet().iterator().next();
        List<LakeWriter.AnswerRow> v1Before = List.copyOf(lake.answers);
        assertThat(v1Before).hasSize(2);

        // version 2 adds a yes/no question
        JsonNode doc = json.readTree(mvc.perform(post("/api/surveys/" + survey + "/versions").with(CREATOR).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        ObjectNode draft = (ObjectNode) doc;
        ObjectNode q = json.createObjectNode().put("qid", "vegan").put("type", "YES_NO").put("text", "Vegan?").put("required", false);
        ((ArrayNode) draft.get("sections").get(0).get("questions")).add(q);
        mvc.perform(put("/api/surveys/" + survey + "/draft").with(CREATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(draft))).andExpect(status().isOk());
        mvc.perform(post("/api/surveys/" + survey + "/publish").with(CREATOR).with(csrf())).andExpect(status().isOk());
        String t2 = api.campaign(CREATOR, survey, "\"surveyVersion\":2").get("shareToken").asText();

        JsonNode form = api.form(t2);
        JsonNode qs = form.get("sections").get(0).get("questions");
        assertThat(qs).hasSize(3);
        String body = "{\"answers\":[{\"questionId\":" + qs.get(0).get("id") + ",\"optionId\":" + qs.get(0).get("options").get(0).get("id")
                + "},{\"questionId\":" + qs.get(1).get("id") + ",\"text\":\"v2 answer\"},{\"questionId\":" + qs.get(2).get("id") + ",\"value\":\"yes\"}]}";
        mvc.perform(post("/r/" + t2 + "/responses").header("X-Respondent", "1").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated());

        dims.sync(lake);
        sink.drain(lake, 10);

        var questions = lake.dims.get("questions").values();
        assertThat(questions.stream().filter(r -> r.get("machine_name").equals("pizza"))).hasSize(2); // one row per question version
        assertThat(questions.stream().filter(r -> r.get("machine_name").equals("vegan")).map(r -> r.get("survey_version"))).containsExactly(2);
        assertThat(lake.responses).hasSize(2);
        assertThat(lake.answersOf(v1Response)).containsOnlyKeys("pizza", "why"); // the v1 response is as before
        assertThat(lake.answers.stream().filter(a -> a.responseId().equals(v1Response))).containsExactlyInAnyOrderElementsOf(v1Before);
        String v2Response = lake.responses.keySet().stream().filter(k -> !k.equals(v1Response)).findFirst().orElseThrow();
        assertThat(lake.answersOf(v2Response)).containsOnlyKeys("pizza", "why", "vegan").containsEntry("vegan", "yes");
        assertThat(lake.responses.get(v2Response).surveyVersion()).isEqualTo(2);
    }

    @Test
    void anOldEventWithoutTheNewerOptionalFieldsStillLoads() throws Exception {
        EventOutbox e = new EventOutbox();
        e.setEventId("00000000-0000-5000-8000-000000000009");
        e.setType("survey.response.submitted");
        e.setSubject("old");
        e.setCampaignId(1L);
        e.setSubmissionId("old");
        e.setPayload("{\"specversion\":\"1.0\",\"data\":{\"responseId\":\"old\",\"surveyId\":1,\"surveyVersion\":1,\"campaignId\":1,"
                + "\"submittedAt\":\"2026-01-01T00:00:00Z\",\"revision\":1,\"answers\":{},\"answerRows\":[{\"question\":\"q\",\"questionType\":\"SHORT_TEXT\",\"value\":\"x\"}]}}");
        e.setStatus(EventOutbox.Status.UNPUBLISHED);
        jdbc.update("delete from event_outbox");
        outboxRepo.save(e);
        InMemoryLake lake = new InMemoryLake();
        sink.drain(lake, 10);
        assertThat(lake.responses.get("old").respondentId()).isNull();
        assertThat(lake.responses.get("old").attributes()).isEmpty();
        assertThat(lake.answersOf("old")).containsEntry("q", "x");
    }

    @Autowired com.example.questionnaire.events.EventOutboxRepository outboxRepo;
}
