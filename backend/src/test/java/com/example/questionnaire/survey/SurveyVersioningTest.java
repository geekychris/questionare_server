package com.example.questionnaire.survey;

import com.example.questionnaire.dto.CampaignDTO;
import com.example.questionnaire.service.CampaignService;
import com.example.questionnaire.support.TestData;
import com.example.questionnaire.survey.SurveyDocument.QuestionDoc;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;

import static com.example.questionnaire.support.TestData.OWNER;
import static com.example.questionnaire.support.TestData.q;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Draft → published, new versions, and what stays stable across them. */
@SpringBootTest
@AutoConfigureMockMvc
class SurveyVersioningTest {

    @Autowired
    SurveyService surveys;
    @Autowired
    CampaignService campaigns;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    MockMvc mvc;

    @BeforeEach
    void clean() {
        TestData.clean(jdbc);
    }

    static int code(Throwable t) {
        return ((ResponseStatusException) t).getStatusCode().value();
    }

    @Test
    void publishedVersionIsImmutable() {
        SurveyDocument v1 = TestData.published(surveys, OWNER, TestData.lunch());
        assertThat(v1.versionNo()).isEqualTo(1);
        assertThat(v1.editable()).isFalse();
        assertThatThrownBy(() -> surveys.saveDraft(v1.id(), v1, OWNER)).isInstanceOf(ResponseStatusException.class)
                .satisfies(t -> assertThat(code(t)).isEqualTo(409));
        assertThatThrownBy(() -> surveys.publish(v1.id(), OWNER)).satisfies(t -> assertThat(code(t)).isEqualTo(409));
    }

    @Test
    void editingAPublishedSurveyMakesADraftThatCopiesQidsAndMachineNames() {
        SurveyDocument v1 = TestData.published(surveys, OWNER, TestData.lunch());
        SurveyDocument v2 = surveys.newVersion(v1.id(), OWNER);
        assertThat(v2.versionNo()).isEqualTo(2);
        assertThat(v2.status()).isEqualTo("DRAFT");
        assertThat(v2.editable()).isTrue();
        assertThat(v2.latestPublishedVersion()).isEqualTo(1);
        assertThat(v2.allQuestions().stream().map(QuestionDoc::qid)).containsExactlyElementsOf(v1.allQuestions().stream().map(QuestionDoc::qid).toList());
        assertThat(v2.allQuestions().stream().map(QuestionDoc::machineName)).containsExactly("place", "comments");
        // asking again returns the same draft
        assertThat(surveys.newVersion(v1.id(), OWNER).versionId()).isEqualTo(v2.versionId());
        // v1 is still readable as it was
        assertThat(surveys.get(v1.id(), 1, OWNER).status()).isEqualTo("PUBLISHED");
    }

    @Test
    void changingTextInANewVersionLeavesTheMachineNameAlone() {
        SurveyDocument v1 = TestData.published(surveys, OWNER, TestData.lunch());
        SurveyDocument v2 = surveys.newVersion(v1.id(), OWNER);
        List<QuestionDoc> qs = new ArrayList<>(v2.allQuestions());
        QuestionDoc first = qs.get(0);
        qs.set(0, new QuestionDoc(first.qid(), null, first.type(), "Where shall we go for lunch?", first.required(), null, null, first.options()));
        SurveyDocument saved = surveys.saveDraft(v1.id(), withQuestions(v2, qs), OWNER);
        assertThat(saved.allQuestions().get(0).text()).isEqualTo("Where shall we go for lunch?");
        assertThat(saved.allQuestions().get(0).machineName()).isEqualTo("place");
        assertThat(saved.allQuestions().get(0).qid()).isEqualTo(first.qid());
    }

    @Test
    void renamingAMachineNameAfterFirstPublishIsRefused() {
        SurveyDocument v1 = TestData.published(surveys, OWNER, TestData.lunch());
        SurveyDocument v2 = surveys.newVersion(v1.id(), OWNER);
        List<QuestionDoc> qs = new ArrayList<>(v2.allQuestions());
        QuestionDoc first = qs.get(0);
        qs.set(0, new QuestionDoc(first.qid(), "renamed", first.type(), first.text(), first.required(), null, null, first.options()));
        assertThatThrownBy(() -> surveys.saveDraft(v1.id(), withQuestions(v2, qs), OWNER))
                .satisfies(t -> assertThat(code(t)).isEqualTo(409));
        // a question that was never published may still be renamed (and a new one can't take a frozen name)
        qs.set(0, first);
        qs.add(q("extra", "SHORT_TEXT", "Extra", false));
        SurveyDocument v2b = surveys.saveDraft(v1.id(), withQuestions(v2, qs), OWNER);
        String extraName = v2b.allQuestions().get(2).machineName();
        assertThat(extraName).isEqualTo("extra");
        qs.set(2, new QuestionDoc("extra", "place", "SHORT_TEXT", "Extra", false, null, null, List.of()));
        assertThatThrownBy(() -> surveys.saveDraft(v1.id(), withQuestions(v2, qs), OWNER)).isInstanceOf(RuntimeException.class);
        qs.set(2, new QuestionDoc("extra", "extra_renamed", "SHORT_TEXT", "Extra", false, null, null, List.of()));
        assertThat(surveys.saveDraft(v1.id(), withQuestions(v2, qs), OWNER).allQuestions().get(2).machineName()).isEqualTo("extra_renamed");
    }

    @Test
    void neverPublishedDraftMayRenameMachineNames() {
        SurveyDocument d = surveys.create("Draft only", null, OWNER);
        SurveyDocument saved = surveys.saveDraft(d.id(), TestData.doc("Draft only", q("a", "SHORT_TEXT", "Hello there", false)), OWNER);
        assertThat(saved.allQuestions().get(0).machineName()).isEqualTo("hello_there");
        QuestionDoc a = saved.allQuestions().get(0);
        SurveyDocument renamed = surveys.saveDraft(d.id(), TestData.doc("Draft only",
                new QuestionDoc("a", "greeting", "SHORT_TEXT", "Hello there", false, null, null, List.of())), OWNER);
        assertThat(renamed.allQuestions().get(0).machineName()).isEqualTo("greeting");
        assertThat(a.qid()).isEqualTo("a");
    }

    @Test
    void publishingTheNextVersionBumpsTheVersionNumber() {
        SurveyDocument v1 = TestData.published(surveys, OWNER, TestData.lunch());
        surveys.newVersion(v1.id(), OWNER);
        SurveyDocument v2 = surveys.publish(v1.id(), OWNER);
        assertThat(v2.versionNo()).isEqualTo(2);
        assertThat(v2.status()).isEqualTo("PUBLISHED");
        assertThat(surveys.list(OWNER).get(0).latestVersion()).isEqualTo(2);
        assertThat(surveys.list(OWNER).get(0).publishedVersion()).isEqualTo(2);
        assertThat(surveys.get(v1.id(), null, OWNER).versionNo()).isEqualTo(2);
    }

    @Test
    void aCampaignStaysOnItsVersionUntilUpgradedAndResponsesRecordTheVersion() throws Exception {
        SurveyDocument v1 = TestData.published(surveys, OWNER, TestData.lunch());
        CampaignDTO c1 = TestData.campaign(campaigns, v1.id(), OWNER, false);
        assertThat(c1.getSurveyVersion()).isEqualTo(1);

        // v2 changes a question's wording and adds one
        SurveyDocument d2 = surveys.newVersion(v1.id(), OWNER);
        List<QuestionDoc> qs = new ArrayList<>(d2.allQuestions());
        QuestionDoc first = qs.get(0);
        qs.set(0, new QuestionDoc(first.qid(), null, first.type(), "Where to eat?", true, null, null, first.options()));
        qs.add(q("dessert", "SHORT_TEXT", "Dessert?", false));
        surveys.saveDraft(v1.id(), withQuestions(d2, qs), OWNER);
        surveys.publish(v1.id(), OWNER);

        // the v1 campaign still renders v1
        mvc.perform(get("/r/" + c1.getShareToken() + "/form")).andExpect(status().isOk())
                .andExpect(jsonPath("$.sections[0].questions.length()").value(2))
                .andExpect(jsonPath("$.sections[0].questions[0].text").value("Place"));
        String a1 = answersFor(c1.getShareToken());
        mvc.perform(TestData.submit(c1.getShareToken(), a1)).andExpect(status().isCreated());
        assertThat(jdbc.queryForList("select distinct v.version_no from user_responses r join survey_versions v on v.id = r.survey_version_id", Integer.class))
                .containsExactly(1);

        CampaignDTO current = campaigns.getCampaign(c1.getId(), OWNER);
        assertThat(current.getNewerVersionAvailable()).isEqualTo(2);
        CampaignDTO upgraded = campaigns.upgrade(c1.getId(), null, OWNER);
        assertThat(upgraded.getSurveyVersion()).isEqualTo(2);
        mvc.perform(get("/r/" + c1.getShareToken() + "/form")).andExpect(jsonPath("$.sections[0].questions.length()").value(3))
                .andExpect(jsonPath("$.sections[0].questions[0].text").value("Where to eat?"));
        // a campaign created now pins v2 and a response records version 2
        CampaignDTO c2 = TestData.campaign(campaigns, v1.id(), OWNER, false);
        assertThat(c2.getSurveyVersion()).isEqualTo(2);
        mvc.perform(TestData.submit(c2.getShareToken(), answersFor(c2.getShareToken()))).andExpect(status().isCreated());
        assertThat(jdbc.queryForList("select v.version_no from user_responses r join survey_versions v on v.id = r.survey_version_id "
                + "where r.campaign_id = ?", Integer.class, c2.getId())).containsOnly(2);
    }

    private String answersFor(String token) throws Exception {
        var api = new com.example.questionnaire.support.ApiHelper(mvc, new com.fasterxml.jackson.databind.ObjectMapper());
        return api.lunchAnswers(api.form(token), "ok");
    }

    @Test
    void duplicateGetsNewIdsNewQidsSameMachineNamesAndIsADraft() {
        SurveyDocument v1 = TestData.published(surveys, OWNER, TestData.lunch());
        SurveyDocument copy = surveys.duplicate(v1.id(), OWNER);
        assertThat(copy.id()).isNotEqualTo(v1.id());
        assertThat(copy.status()).isEqualTo("DRAFT");
        assertThat(copy.versionNo()).isEqualTo(1);
        assertThat(copy.title()).isEqualTo("Lunch <survey> (copy)");
        assertThat(copy.allQuestions().stream().map(QuestionDoc::qid)).doesNotContainAnyElementsOf(v1.allQuestions().stream().map(QuestionDoc::qid).toList());
        assertThat(copy.allQuestions().stream().map(QuestionDoc::machineName)).containsExactly("place", "comments");
        assertThat(copy.key()).isNotEqualTo(v1.key());
        assertThat(copy.everPublished()).isFalse();
    }

    @Test
    void duplicateRemapsShowIfRules() {
        QuestionDoc dependent = TestData.showIf(q("two", "SHORT_TEXT", "Why", false), "one", "eq", "yes");
        SurveyDocument v1 = TestData.published(surveys, OWNER, TestData.doc("Rules", q("one", "YES_NO", "Happy", false), dependent));
        SurveyDocument copy = surveys.duplicate(v1.id(), OWNER);
        QuestionDoc one = copy.allQuestions().get(0);
        QuestionDoc two = copy.allQuestions().get(1);
        assertThat(two.showIf().qid()).isEqualTo(one.qid()).isNotEqualTo("one");
    }

    private static SurveyDocument withQuestions(SurveyDocument d, List<QuestionDoc> qs) {
        return TestData.doc(d.title(), qs.toArray(new QuestionDoc[0]));
    }
}
