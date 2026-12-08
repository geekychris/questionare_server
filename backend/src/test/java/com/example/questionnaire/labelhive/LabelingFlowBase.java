package com.example.questionnaire.labelhive;

import com.example.questionnaire.support.ApiHelper;
import com.example.questionnaire.support.CampaignFlowBase;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.util.List;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The survey app with the LabelHive integration on, talking to {@link FakeLabelHive}. */
@TestPropertySource(properties = {"app.pseudonym.salt=labeling-test-salt", "app.labelhive.retry-backoff-millis=1", "app.labelhive.poll-millis=3600000"})
public abstract class LabelingFlowBase extends CampaignFlowBase {

    public static final FakeLabelHive HIVE;

    static {
        try {
            HIVE = new FakeLabelHive();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void labelhive(DynamicPropertyRegistry r) {
        r.add("app.labelhive.enabled", () -> "true");
        r.add("app.labelhive.base-url", HIVE::url);
        r.add("app.labelhive.token", () -> FakeLabelHive.TOKEN);
    }

    @Autowired protected LabelingRunService labeling;
    @Autowired protected LabelingRunRepository runs;
    @Autowired protected LabelingItemRepository items;
    @Autowired protected ResponseLabelRepository labels;

    @BeforeEach
    void resetHive() {
        HIVE.reset();
    }

    /** A lunch campaign with an open link and one response per text; returns the campaign id. */
    protected long openCampaignWith(String... texts) throws Exception {
        JsonNode c = campaign(CREATOR, null);
        String token = c.get("shareToken").asText();
        for (String t : texts) {
            JsonNode form = api.form(token);
            mvc.perform(post("/r/" + token + "/responses").header("X-Respondent", "1").contentType(MediaType.APPLICATION_JSON)
                    .content(api.lunchAnswers(form, t))).andExpect(status().isCreated());
        }
        return c.get("id").asLong();
    }

    /** One more open-link response to the campaign; returns its submission id. */
    protected String answer(long campaignId, String text) throws Exception {
        String token = jdbc.queryForObject("select share_token from campaigns where id = ?", String.class, campaignId);
        JsonNode form = api.form(token);
        mvc.perform(post("/r/" + token + "/responses").header("X-Respondent", "1").contentType(MediaType.APPLICATION_JSON)
                .content(api.lunchAnswers(form, text))).andExpect(status().isCreated());
        return jdbc.queryForObject("select submission_id from user_responses where campaign_id = ? and text_response = ?", String.class, campaignId, text);
    }

    /** Makes the response a personal-link answer of a new recipient with this email and status; returns the recipient id. */
    protected long asRecipient(long campaignId, String submissionId, String email, String status) {
        jdbc.update("insert into campaign_recipients (campaign_id, email, status, reminder_count, created_at) values (?, ?, ?, 0, now())", campaignId, email, status);
        Long rid = jdbc.queryForObject("select id from campaign_recipients where campaign_id = ? and email = ?", Long.class, campaignId, email);
        jdbc.update("update user_responses set recipient_id = ? where submission_id = ?", rid, submissionId);
        return rid;
    }

    protected List<String> submissionIds(long campaignId) {
        return jdbc.queryForList("select distinct submission_id from user_responses where campaign_id = ? order by submission_id", String.class, campaignId);
    }

    protected static LabelingRunService.CreateRequest request(LabelPreset preset, String... questions) {
        return new LabelingRunService.CreateRequest(List.of(questions), preset, preset == LabelPreset.TOPIC ? List.of("price", "service") : null,
                null, 3, null, null, null);
    }

    protected static final com.example.questionnaire.security.CurrentUser OWNER_USER = com.example.questionnaire.support.TestData.OWNER;
    protected static final String LUNCH = ApiHelper.LUNCH;
}
