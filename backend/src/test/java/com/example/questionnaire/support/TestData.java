package com.example.questionnaire.support;

import com.example.questionnaire.dto.CampaignDTO;
import com.example.questionnaire.security.CurrentUser;
import com.example.questionnaire.service.CampaignService;
import com.example.questionnaire.survey.ShowIf;
import com.example.questionnaire.survey.SurveyDocument;
import com.example.questionnaire.survey.SurveyDocument.OptionDoc;
import com.example.questionnaire.survey.SurveyDocument.QuestionDoc;
import com.example.questionnaire.survey.SurveyDocument.SectionDoc;
import com.example.questionnaire.survey.SurveyService;
import org.springframework.jdbc.core.JdbcTemplate;

import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Builders for surveys and campaigns in tests, and a cleaner that empties the survey tables. */
public final class TestData {

    public static final CurrentUser OWNER = new CurrentUser("pau_owner", "olga", List.of("creator"));
    public static final CurrentUser ADMIN = new CurrentUser("pau_admin", "chris", List.of("admin"));

    private TestData() {
    }

    /** Deletes every response, delivery, campaign and survey (child tables first). */
    public static void clean(JdbcTemplate jdbc) {
        for (String t : new String[]{"response_labels", "labeling_items", "labeling_runs", "event_outbox", "warehouse_checkpoint", "user_responses", "mail_deliveries", "recipient_tokens", "campaign_recipients", "email_suppressions",
                "webhook_deliveries", "campaigns", "answer_options", "questions",
                "sections", "survey_versions", "surveys"}) {
            jdbc.update("delete from " + t);
        }
    }

    public static QuestionDoc q(String qid, String type, String text, boolean required, String... options) {
        return new QuestionDoc(qid, null, type, text, required, null, null, opts(options));
    }

    public static QuestionDoc showIf(QuestionDoc q, String parentQid, String op, Object value) {
        return new QuestionDoc(q.qid(), q.machineName(), q.type(), q.text(), q.required(), new ShowIf(parentQid, op, value), q.config(), q.options());
    }

    public static QuestionDoc rating(String qid, String text, int max, boolean required) {
        return new QuestionDoc(qid, null, "RATING", text, required, null, Map.of("max", max), List.of());
    }

    /** Options: plain text, or "text!" for the allowOther option. */
    public static List<OptionDoc> opts(String... options) {
        List<OptionDoc> out = new ArrayList<>();
        for (String o : options) {
            boolean other = o.endsWith("!");
            out.add(new OptionDoc(null, other ? o.substring(0, o.length() - 1) : o, other ? Boolean.TRUE : null));
        }
        return out;
    }

    public static SurveyDocument doc(String title, QuestionDoc... qs) {
        return new SurveyDocument(null, null, null, null, null, null, null, null, title, "intro of " + title,
                List.of(new SectionDoc(null, null, Arrays.asList(qs))));
    }

    public static SurveyDocument doc(String title, List<SectionDoc> sections) {
        return new SurveyDocument(null, null, null, null, null, null, null, null, title, null, sections);
    }

    /** Creates a survey with the document's content and publishes it; returns the published document. */
    public static SurveyDocument published(SurveyService surveys, CurrentUser user, SurveyDocument d) {
        SurveyDocument created = surveys.create(d.title(), null, user);
        surveys.saveDraft(created.id(), d, user);
        return surveys.publish(created.id(), user);
    }

    public static CampaignDTO campaign(CampaignService campaigns, Long surveyId, CurrentUser user, boolean requireLogin) {
        CampaignDTO c = new CampaignDTO();
        c.setSurveyId(surveyId);
        c.setName("Test campaign");
        c.setRequireLogin(requireLogin);
        c.setOpenLinkEnabled(true); // new campaigns default to no open link; these tests answer through it
        return campaigns.createCampaign(c, user);
    }

    /** A respondent submission to {@code /r/<token>/responses}. */
    public static MockHttpServletRequestBuilder submit(String token, String body) {
        return MockMvcRequestBuilders.post("/r/" + token + "/responses").header("X-Respondent", "1")
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }

    /** The survey every simple test uses: a required single choice (Pizza/Sushi) and an optional comment. */
    public static SurveyDocument lunch() {
        return doc("Lunch <survey>", q("place", "SINGLE_CHOICE", "Place", true, "Pizza", "Sushi"),
                q("comments", "LONG_TEXT", "Comments", false));
    }
}
