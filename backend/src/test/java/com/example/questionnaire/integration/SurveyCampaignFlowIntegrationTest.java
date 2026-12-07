package com.example.questionnaire.integration;

import com.example.questionnaire.dto.CampaignDTO;
import com.example.questionnaire.service.CampaignService;
import com.example.questionnaire.service.UserResponseService;
import com.example.questionnaire.support.TestData;
import com.example.questionnaire.survey.SurveyDocument;
import com.example.questionnaire.survey.SurveyService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The whole path: build a survey, publish, start a campaign, answer through the link, read the results. */
@SpringBootTest
@AutoConfigureMockMvc
class SurveyCampaignFlowIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    SurveyService surveys;
    @Autowired
    CampaignService campaigns;
    @Autowired
    UserResponseService userResponses;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ObjectMapper json;

    @BeforeEach
    void clean() {
        TestData.clean(jdbc);
    }

    @Test
    void surveyToCampaignToResponses() throws Exception {
        SurveyDocument published = TestData.published(surveys, TestData.OWNER, TestData.lunch());
        assertThat(published.status()).isEqualTo("PUBLISHED");
        assertThat(published.versionNo()).isEqualTo(1);

        CampaignDTO c = TestData.campaign(campaigns, published.id(), TestData.OWNER, false);
        assertThat(c.getSurveyVersion()).isEqualTo(1);
        assertThat(c.getName()).isEqualTo("Test campaign");

        JsonNode form = json.readTree(mvc.perform(get("/r/" + c.getShareToken() + "/form")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        JsonNode qs = form.get("sections").get(0).get("questions");
        assertThat(qs.get(0).get("qid").asText()).isEqualTo("place");
        String body = "{\"answers\":[{\"questionId\":" + qs.get(0).get("id") + ",\"optionId\":" + qs.get(0).get("options").get(1).get("id")
                + "},{\"questionId\":" + qs.get(1).get("id") + ",\"text\":\"yum\"}]}";
        mvc.perform(TestData.submit(c.getShareToken(), body)).andExpect(status().isCreated());

        var admin = oidcLogin().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))
                .idToken(t -> t.subject("pau_admin").claim("preferred_username", "admin"));
        mvc.perform(get("/api/campaigns/" + c.getId()).with(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.responseCount").value(1))
                .andExpect(jsonPath("$.surveyVersion").value(1));
        mvc.perform(get("/api/campaigns/" + c.getId() + "/results").with(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.questions[0].options[1].count").value(1))
                .andExpect(jsonPath("$.questions[1].textAnswers[0]").value("yum"));

        String respondent = jdbc.queryForObject("select user_id from user_responses limit 1", String.class);
        mvc.perform(get("/api/responses/user/" + respondent).with(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
        assertThat(userResponses.getUserResponses(respondent)).hasSize(2);
    }
}
