package com.example.questionnaire.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Drives the builder and campaign APIs over MockMvc, as a signed-in user or an API-token caller. */
public class ApiHelper {

    /** A two-question survey: a required yes/no choice and an optional short text. */
    public static final String LUNCH = """
            {"title":"Lunch","intro":"d","sections":[{"title":null,"questions":[
              {"qid":"pizza","type":"SINGLE_CHOICE","text":"Pizza?","required":true,"options":[{"text":"Yes"},{"text":"No"}]},
              {"qid":"why","type":"SHORT_TEXT","text":"Why?","required":false}]}]}""";

    private final MockMvc mvc;
    private final ObjectMapper json;

    public ApiHelper(MockMvc mvc, ObjectMapper json) {
        this.mvc = mvc;
        this.json = json;
    }

    public JsonNode read(String s) throws Exception {
        return json.readTree(s);
    }

    /** Creates a survey, saves the document into its draft and publishes it; returns the survey id. */
    public long publishedSurvey(RequestPostProcessor who, String docJson) throws Exception {
        long id = draftSurvey(who, docJson);
        mvc.perform(post("/api/surveys/" + id + "/publish").with(who).with(csrf())).andExpect(status().isOk());
        return id;
    }

    public long draftSurvey(RequestPostProcessor who, String docJson) throws Exception {
        JsonNode doc = read(docJson);
        String created = mvc.perform(post("/api/surveys").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":" + json.writeValueAsString(doc.get("title").asText()) + "}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long id = read(created).get("id").asLong();
        mvc.perform(put("/api/surveys/" + id + "/draft").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(docJson))
                .andExpect(status().isOk());
        return id;
    }

    /** POST /api/campaigns for the survey; {@code extra} is more JSON members (without braces) or null. */
    public JsonNode campaign(RequestPostProcessor who, long surveyId, String extra) throws Exception {
        // new campaigns have the anonymous open link off; most tests exercise it, so they get it unless they say otherwise
        boolean said = extra != null && extra.contains("openLinkEnabled");
        return campaignAsPosted(who, surveyId, said ? extra : "\"openLinkEnabled\":true" + (extra == null ? "" : "," + extra));
    }

    /** POST /api/campaigns exactly as given, so defaults apply. */
    public JsonNode campaignAsPosted(RequestPostProcessor who, long surveyId, String extra) throws Exception {
        String body = "{\"surveyId\":" + surveyId + (extra == null ? "" : "," + extra) + "}";
        return read(mvc.perform(post("/api/campaigns").with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
    }

    /** A published survey and a campaign for it; returns the campaign. */
    public JsonNode lunchCampaign(RequestPostProcessor who, String extra) throws Exception {
        return campaign(who, publishedSurvey(who, LUNCH), extra);
    }

    public JsonNode form(String token) throws Exception {
        return form(token, null);
    }

    /** The respondent form, fetched as {@code who} (null: anonymous, like a respondent without an account). */
    public JsonNode form(String token, RequestPostProcessor who) throws Exception {
        var req = get("/r/" + token + "/form");
        if (who != null) req.with(who);
        return read(mvc.perform(req).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    /** A submission for the lunch survey: the first option of the choice, and the text. */
    public String lunchAnswers(JsonNode form, String text) {
        JsonNode qs = form.get("sections").get(0).get("questions");
        return "{\"answers\":[{\"questionId\":" + qs.get(0).get("id") + ",\"optionId\":" + qs.get(0).get("options").get(0).get("id")
                + "},{\"questionId\":" + qs.get(1).get("id") + ",\"text\":" + quote(text) + "}]}";
    }

    public String quote(String s) {
        try {
            return json.writeValueAsString(s);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
