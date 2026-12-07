package com.example.questionnaire.export;

import com.example.questionnaire.dto.CampaignDTO;
import com.example.questionnaire.service.CampaignService;
import com.example.questionnaire.support.TestData;
import com.example.questionnaire.survey.SurveyDocument;
import com.example.questionnaire.survey.SurveyService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.ArrayList;
import java.util.List;

import static com.example.questionnaire.support.TestData.OWNER;
import static com.example.questionnaire.support.TestData.q;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A survey with every kind of answer, a campaign and a way to answer it; pages of two so downloads must walk the cursor. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "app.export.download-page-size=2")
abstract class DownloadTestSupport {

    @Autowired MockMvc mvc;
    @Autowired SurveyService surveys;
    @Autowired CampaignService campaigns;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    @BeforeEach
    void clean() {
        TestData.clean(jdbc);
    }

    SurveyDocument survey() {
        return TestData.doc("Product", q("colour", "SINGLE_CHOICE", "Colour", false, "Red", "Blue"),
                q("tags", "MULTIPLE_CHOICE", "Tags", false, "Fast", "Cheap", "Nice"),
                TestData.rating("score", "Score", 5, false),
                q("how", "OTHER", "How did you hear", false, "Friend", "Elsewhere!"),
                q("said", "LONG_TEXT", "What do you think, really?", false));
    }

    CampaignDTO campaign(SurveyDocument published) {
        return TestData.campaign(campaigns, published.id(), OWNER, false);
    }

    void answer(CampaignDTO c, String colour, String[] tags, int score, String said) throws Exception {
        JsonNode form = json.readTree(mvc.perform(get("/r/" + c.getShareToken() + "/form")).andReturn().getResponse().getContentAsString());
        JsonNode qs = form.get("sections").get(0).get("questions");
        List<String> parts = new ArrayList<>();
        parts.add("{\"questionId\":" + qs.get(0).get("id") + ",\"optionId\":" + optionId(qs.get(0), colour) + "}");
        List<String> ids = new ArrayList<>();
        for (String t : tags) {
            ids.add(String.valueOf(optionId(qs.get(1), t)));
        }
        parts.add("{\"questionId\":" + qs.get(1).get("id") + ",\"optionIds\":[" + String.join(",", ids) + "]}");
        parts.add("{\"questionId\":" + qs.get(2).get("id") + ",\"value\":\"" + score + "\"}");
        parts.add("{\"questionId\":" + qs.get(3).get("id") + ",\"optionId\":" + optionId(qs.get(3), "elsewhere") + ",\"otherText\":\"a poster\"}");
        parts.add("{\"questionId\":" + qs.get(4).get("id") + ",\"text\":" + json.writeValueAsString(said) + "}");
        mvc.perform(TestData.submit(c.getShareToken(), "{\"answers\":[" + String.join(",", parts) + "]}")).andExpect(status().isCreated());
    }

    long optionId(JsonNode q, String value) {
        for (JsonNode o : q.get("options")) {
            if (o.get("value").asText().equals(value)) {
                return o.get("id").asLong();
            }
        }
        throw new IllegalArgumentException(value);
    }

    /** Five responses, the third starting with a spreadsheet formula. */
    CampaignDTO fiveResponses() throws Exception {
        CampaignDTO c = campaign(TestData.published(surveys, OWNER, survey()));
        answer(c, "blue", new String[]{"fast", "nice"}, 4, "Loved it, truly");
        answer(c, "red", new String[]{"cheap"}, 2, "Meh");
        answer(c, "red", new String[]{"fast"}, 5, "=HYPERLINK(\"http://evil\")");
        answer(c, "blue", new String[]{"fast", "cheap", "nice"}, 3, "ok");
        answer(c, "blue", new String[]{}, 1, "bad");
        return c;
    }
}
