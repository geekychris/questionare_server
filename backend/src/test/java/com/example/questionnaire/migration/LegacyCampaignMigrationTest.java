package com.example.questionnaire.migration;

import com.example.questionnaire.repository.CampaignRepository;
import com.example.questionnaire.support.TestData;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Boots the app on a database that still has the pre-SURVEY-2 schema and data (legacy-schema.sql):
 * phase 1 renames campaigns, Hibernate adds the new tables, phase 2 copies the data over.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:legacydb;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.jpa.hibernate.ddl-auto=update",
        "spring.sql.init.mode=never"})
@AutoConfigureMockMvc
@ContextConfiguration(initializers = LegacyCampaignMigrationTest.LegacySchema.class)
class LegacyCampaignMigrationTest {

    /** Creates the old schema before the application context (and so Hibernate) starts. */
    static class LegacySchema implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override
        public void initialize(ConfigurableApplicationContext ctx) {
            try (Connection c = DriverManager.getConnection("jdbc:h2:mem:legacydb;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE", "sa", "")) {
                new ResourceDatabasePopulator(new ClassPathResource("legacy-schema.sql")).populate(c);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    LegacyCampaignMigration migration;
    @Autowired
    CampaignRepository campaigns;
    @Autowired
    MockMvc mvc;

    @Test
    void legacyCampaignsBecomeSurveysVersionsAndCampaignsWithTheSameIdsAndTokens() {
        assertThat(jdbc.queryForObject("select count(*) from surveys where id <= 2", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from survey_versions where status = 'PUBLISHED' and version_no = 1", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from campaigns where id <= 2", Integer.class)).isEqualTo(2);
        Map<String, Object> c1 = jdbc.queryForMap("select * from campaigns where id = 1");
        assertThat(c1.get("SHARE_TOKEN")).isEqualTo("AAAAAAAAAAAAAAAAAAAAAA");
        assertThat(c1.get("NAME")).isEqualTo("Lunch survey");
        assertThat(c1.get("SURVEY_VERSION_ID")).isEqualTo(1L);
        assertThat(c1.get("WEBHOOK_URL")).isEqualTo("https://hooks.example.test/in");
        assertThat(c1.get("OWNER_SUB")).isEqualTo("pau_owner");
        Map<String, Object> c2 = jdbc.queryForMap("select * from campaigns where id = 2");
        assertThat(c2.get("SHARE_TOKEN")).isEqualTo("BBBBBBBBBBBBBBBBBBBBBB");
        assertThat(c2.get("ACTIVE")).isEqualTo(false);
        assertThat(c2.get("REQUIRE_LOGIN")).isEqualTo(true);
        assertThat(jdbc.queryForObject("select title from surveys where id = 2", String.class)).isEqualTo("Café résumé");
        assertThat(jdbc.queryForObject("select survey_key from surveys where id = 2", String.class)).isEqualTo("cafe_resume");
    }

    @Test
    void migratedCampaignsGetTheSurvey3DefaultsAndTheOldShareLinkKeepsWorking() throws Exception {
        for (long id : new long[]{1, 2}) {
            Map<String, Object> c = jdbc.queryForMap("select * from campaigns where id = ?", id);
            assertThat(c.get("OPEN_LINK_ENABLED")).isEqualTo(true);
            assertThat(c.get("ALLOW_EDIT")).isEqualTo(false);
            assertThat(c.get("CARRY_ATTRIBUTES")).isEqualTo(false);
            assertThat(c.get("INVITE_BODY")).isNull();
        }
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/r/AAAAAAAAAAAAAAAAAAAAAA/form"))
                .andExpect(status().isOk());
    }

    @Test
    void legacyTableIsKept() {
        assertThat(jdbc.queryForObject("select count(*) from legacy_campaigns", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from schema_migrations where id = ?", Integer.class,
                LegacyCampaignMigration.MARKER)).isEqualTo(1);
    }

    @Test
    void questionsKeepTheirIdsAndGainQidMachineNameAndType() {
        List<Map<String, Object>> qs = jdbc.queryForList("select * from questions order by id");
        assertThat(qs).hasSize(4);
        assertThat(qs.stream().map(q -> q.get("QID")).distinct()).hasSize(4).doesNotContainNull();
        assertThat(qs.get(0).get("MACHINE_NAME")).isEqualTo("where_shall_we_eat");
        assertThat(qs.get(0).get("TYPE")).isEqualTo("SINGLE_CHOICE");
        assertThat(qs.get(0).get("SURVEY_VERSION_ID")).isEqualTo(1L);
        assertThat(qs.get(1).get("TYPE")).isEqualTo("SHORT_TEXT");
        // a duplicate text in the same survey gets _2; a null type with no options is a text question
        assertThat(qs.get(1).get("MACHINE_NAME")).isEqualTo("comments");
        assertThat(qs.get(2).get("MACHINE_NAME")).isEqualTo("comments_2");
        assertThat(qs.get(2).get("TYPE")).isEqualTo("SHORT_TEXT");
        // a null type with options is a (single) choice question
        assertThat(qs.get(3).get("TYPE")).isEqualTo("SINGLE_CHOICE");
        assertThat(jdbc.queryForObject("select value_code from answer_options where id = 2", String.class)).isEqualTo("sushi");
    }

    @Test
    void responsesKeepTheirQuestionAndGainSubmissionCampaignAndVersion() {
        List<Map<String, Object>> rs = jdbc.queryForList("select * from user_responses where id <= 4 order by id");
        assertThat(rs).hasSize(4);
        assertThat(rs).allSatisfy(r -> {
            assertThat(r.get("SUBMISSION_ID")).isNotNull();
            assertThat(r.get("CAMPAIGN_ID")).isNotNull();
            assertThat(r.get("SURVEY_VERSION_ID")).isEqualTo(r.get("CAMPAIGN_ID"));
        });
        assertThat(rs.get(0).get("QUESTION_ID")).isEqualTo(1L);
        // the two answers of one respondent to one campaign are one submission
        assertThat(rs.get(0).get("SUBMISSION_ID")).isEqualTo(rs.get(1).get("SUBMISSION_ID"));
        assertThat(rs.get(0).get("SUBMISSION_ID")).isNotEqualTo(rs.get(2).get("SUBMISSION_ID"));
    }

    @Test
    void runningTheMigrationAgainChangesNothing() {
        Integer surveys = jdbc.queryForObject("select count(*) from surveys", Integer.class);
        Integer campaignCount = jdbc.queryForObject("select count(*) from campaigns", Integer.class);
        Integer questions = jdbc.queryForObject("select count(distinct qid) from questions", Integer.class);
        assertThat(migration.migrate()).isZero();
        assertThat(jdbc.queryForObject("select count(*) from surveys", Integer.class)).isEqualTo(surveys);
        assertThat(jdbc.queryForObject("select count(distinct qid) from questions", Integer.class)).isEqualTo(questions);
        // even without the marker the copy is idempotent
        jdbc.update("delete from schema_migrations");
        assertThat(migration.migrate()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from surveys", Integer.class)).isEqualTo(surveys);
        assertThat(jdbc.queryForObject("select count(*) from campaigns where id <= 2", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(distinct qid) from questions", Integer.class)).isEqualTo(questions);
        assertThat(jdbc.queryForObject("select machine_name from questions where id = 3", String.class)).isEqualTo("comments_2");
    }

    @Test
    void oldShareLinkStillServesTheFormAndAcceptsASubmission() throws Exception {
        mvc.perform(get("/r/AAAAAAAAAAAAAAAAAAAAAA/form")).andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Lunch survey"))
                .andExpect(jsonPath("$.sections[0].questions.length()").value(3))
                .andExpect(jsonPath("$.sections[0].questions[0].options[1].text").value("Sushi"));
        // a new answer (choice by the old numeric option id, as the old page sent it)
        String body = "{\"answers\":[{\"questionId\":1,\"optionIds\":[1]},{\"questionId\":2,\"text\":\"great\"}]}";
        mvc.perform(TestData.submit("AAAAAAAAAAAAAAAAAAAAAA", body)).andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("select count(*) from user_responses where campaign_id = 1", Integer.class)).isEqualTo(5);
        // the closed legacy campaign still answers 410
        mvc.perform(get("/r/BBBBBBBBBBBBBBBBBBBBBB/form")).andExpect(status().isGone());
    }

    @Test
    void legacyYesNoQuestionRefusesTwoAnswers() throws Exception {
        mvc.perform(get("/r/AAAAAAAAAAAAAAAAAAAAAA/form")).andExpect(status().isOk())
                .andExpect(jsonPath("$.sections[0].questions[0].type").value("SINGLE_CHOICE"));
        Integer before = jdbc.queryForObject("select count(*) from user_responses", Integer.class);
        String two = "{\"answers\":[{\"questionId\":1,\"optionIds\":[1,2]}]}";
        mvc.perform(TestData.submit("AAAAAAAAAAAAAAAAAAAAAA", two)).andExpect(status().is4xxClientError());
        assertThat(jdbc.queryForObject("select count(*) from user_responses", Integer.class)).isEqualTo(before);
    }

    @Test
    void repairsDatabasesMigratedByTheEarlierBuild() {
        long builderQ = 900;
        jdbc.update("insert into questions (id, text, type, required, order_index, campaign_id, survey_version_id, section_id, qid, machine_name) "
                + "values (?, 'Pick many', 'MULTIPLE_CHOICE', false, 9, null, 1, 1, 'builder-made-q', 'pick_many')", builderQ);
        try {
            jdbc.update("update questions set type = 'MULTIPLE_CHOICE' where id = 1");
            jdbc.update("delete from schema_migrations where id = ?", LegacyCampaignMigration.REPAIR_MARKER);
            assertThat(migration.migrate()).isZero();
            assertThat(jdbc.queryForObject("select type from questions where id = 1", String.class)).isEqualTo("SINGLE_CHOICE");
            assertThat(jdbc.queryForObject("select type from questions where id = ?", String.class, builderQ)).isEqualTo("MULTIPLE_CHOICE");
            // a second run changes nothing, even for a legacy-origin row set back by hand
            jdbc.update("update questions set type = 'MULTIPLE_CHOICE' where id = 1");
            migration.migrate();
            assertThat(jdbc.queryForObject("select type from questions where id = 1", String.class)).isEqualTo("MULTIPLE_CHOICE");
            assertThat(jdbc.queryForObject("select count(*) from schema_migrations where id = ?", Integer.class,
                    LegacyCampaignMigration.REPAIR_MARKER)).isEqualTo(1);
        } finally {
            jdbc.update("update questions set type = 'SINGLE_CHOICE' where id = 1");
            jdbc.update("delete from questions where id = ?", builderQ);
        }
    }

    @org.springframework.transaction.annotation.Transactional
    @Test
    void newRowsGetFreshIdsAfterTheMigration() {
        Long id = campaigns.save(newCampaign()).getId();
        assertThat(id).isGreaterThan(2L);
        campaigns.deleteById(id);
    }

    private com.example.questionnaire.model.Campaign newCampaign() {
        com.example.questionnaire.model.Campaign c = new com.example.questionnaire.model.Campaign();
        c.setName("new");
        c.setSurveyVersion(campaigns.findById(1L).orElseThrow().getSurveyVersion());
        return c;
    }
}
