package com.example.questionnaire.migration;

import com.example.questionnaire.model.QuestionType;
import com.example.questionnaire.survey.MachineNames;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Phase 2 of the legacy migration (docs/MIGRATION.md): copies each row of {@code legacy_campaigns}
 * (renamed by {@link LegacyRenameProcessor}) into the new model with the SAME ids and share tokens:
 * a Survey, its published version 1, one section, the questions re-pointed to that version (gaining
 * qid and machine_name), and a Campaign. Responses keep their question and gain submission_id,
 * campaign_id and survey_version_id. Every step is idempotent, and a marker row in
 * {@code schema_migrations} records completion. {@code legacy_campaigns} is kept for rollback.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LegacyCampaignMigration implements ApplicationRunner {

    public static final String MARKER = "survey-2-split-campaigns";
    /** Repair for databases already migrated by the first build, which kept legacy MULTIPLE_CHOICE as multi-select. */
    public static final String REPAIR_MARKER = "survey-2-legacy-single-choice";
    private static final Logger log = LoggerFactory.getLogger(LegacyCampaignMigration.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final DataSource dataSource;

    public LegacyCampaignMigration(DataSource dataSource, PlatformTransactionManager txm) {
        this.dataSource = dataSource;
        this.jdbc = new JdbcTemplate(dataSource);
        this.tx = new TransactionTemplate(txm);
    }

    @Override
    public void run(ApplicationArguments args) {
        migrate();
    }

    /** Runs the data copy if there is anything to do; returns the number of legacy campaigns converted. */
    public int migrate() {
        if (!legacyTableExists()) {
            return 0;
        }
        jdbc.execute("CREATE TABLE IF NOT EXISTS schema_migrations (id VARCHAR(100) PRIMARY KEY, applied_at TIMESTAMP)");
        int converted = 0;
        if (!marked(MARKER)) {
            Integer n = tx.execute(status -> copy());
            log.info("legacy migration phase 2: converted {} legacy campaign(s) to survey + published version + campaign", n);
            converted = n == null ? 0 : n;
        }
        if (!marked(REPAIR_MARKER)) {
            tx.executeWithoutResult(status -> repairSingleChoice());
        }
        return converted;
    }

    private boolean marked(String id) {
        Integer done = jdbc.queryForObject("select count(*) from schema_migrations where id = ?", Integer.class, id);
        return done != null && done > 0;
    }

    /**
     * The old app's MULTIPLE_CHOICE was single-select (its form sent CHOICE and refused repeated answers).
     * Only legacy-origin questions (campaign_id in legacy_campaigns) are touched; builder-made ones have no campaign_id.
     */
    private void repairSingleChoice() {
        int n = jdbc.update("update questions set type = 'SINGLE_CHOICE' where type = 'MULTIPLE_CHOICE' "
                + "and campaign_id in (select id from legacy_campaigns)");
        log.info("legacy migration repair: {} legacy MULTIPLE_CHOICE question(s) set to SINGLE_CHOICE", n);
        jdbc.update("insert into schema_migrations (id, applied_at) select ?, ? where not exists (select 1 from schema_migrations where id = ?)",
                REPAIR_MARKER, Timestamp.valueOf(LocalDateTime.now()), REPAIR_MARKER);
    }

    private boolean legacyTableExists() {
        return Boolean.TRUE.equals(jdbc.execute((java.sql.Connection c) -> LegacyRenameProcessor.tableExists(c, "legacy_campaigns")));
    }

    private int copy() {
        List<Map<String, Object>> legacy = jdbc.queryForList("select * from legacy_campaigns order by id");
        Set<String> surveyKeys = new HashSet<>();
        for (Map<String, Object> row : legacy) {
            Number idn = (Number) row.get("ID");
            long id = idn.longValue();
            String title = str(row.get("TITLE"));
            Timestamp now = Timestamp.valueOf(LocalDateTime.now());
            String key = MachineNames.unique(MachineNames.fromText(title, (int) id), surveyKeys);
            surveyKeys.add(key);
            jdbc.update("insert into surveys (id, survey_key, title, description, owner_sub, owner_name, created_at) "
                    + "select ?, ?, ?, ?, ?, ?, ? where not exists (select 1 from surveys where id = ?)",
                    id, key, title, str(row.get("DESCRIPTION")), row.get("OWNER_SUB"), row.get("OWNER_NAME"), now, id);
            jdbc.update("insert into survey_versions (id, survey_id, version_no, status, title, intro, created_at, published_at) "
                    + "select ?, ?, 1, 'PUBLISHED', ?, ?, ?, ? where not exists (select 1 from survey_versions where id = ?)",
                    id, id, title, str(row.get("DESCRIPTION")), now, now, id);
            jdbc.update("insert into sections (id, survey_version_id, title, order_index) "
                    + "select ?, ?, null, 0 where not exists (select 1 from sections where id = ?)", id, id, id);
            convertQuestions(id);
            Object active = row.get("ACTIVE");
            Object requireLogin = row.get("REQUIRE_LOGIN");
            jdbc.update("insert into campaigns (id, name, survey_version_id, share_token, active, start_date, end_date, "
                    + "require_login, owner_sub, owner_name, webhook_url, webhook_events, invites_sent, created_at, open_link_enabled) "
                    + "select ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, true where not exists (select 1 from campaigns where id = ?)",
                    id, title, id, row.get("SHARE_TOKEN"), truthy(active), row.get("START_DATE"), row.get("END_DATE"),
                    truthy(requireLogin), row.get("OWNER_SUB"), row.get("OWNER_NAME"), row.get("WEBHOOK_URL"),
                    row.get("WEBHOOK_EVENTS"), now, id);
        }
        // Responses: keep the question link; add campaign, version and a submission id (one per respondent per campaign).
        jdbc.update("update user_responses set campaign_id = (select q.campaign_id from questions q where q.id = user_responses.question_id) "
                + "where campaign_id is null and exists (select 1 from questions q where q.id = user_responses.question_id and q.campaign_id is not null)");
        jdbc.update("update user_responses set survey_version_id = campaign_id where survey_version_id is null and campaign_id is not null");
        jdbc.update("update user_responses set submission_id = concat(user_id, '|', campaign_id) where submission_id is null and campaign_id is not null");
        restartIdentities();
        jdbc.update("insert into schema_migrations (id, applied_at) select ?, ? where not exists (select 1 from schema_migrations where id = ?)",
                MARKER, Timestamp.valueOf(LocalDateTime.now()), MARKER);
        return legacy.size();
    }

    private void convertQuestions(long campaignId) {
        jdbc.update("update questions set survey_version_id = ?, section_id = ? where campaign_id = ? and survey_version_id is null",
                campaignId, campaignId, campaignId);
        List<Map<String, Object>> qs = jdbc.queryForList(
                "select id, text, type, qid, machine_name from questions where survey_version_id = ? order by order_index, id", campaignId);
        Set<String> used = new HashSet<>();
        for (Map<String, Object> q : qs) {
            if (q.get("MACHINE_NAME") != null) {
                used.add(q.get("MACHINE_NAME").toString());
            }
        }
        int pos = 0;
        for (Map<String, Object> q : qs) {
            pos++;
            long qidRow = ((Number) q.get("ID")).longValue();
            Integer optionCount = jdbc.queryForObject("select count(*) from answer_options where question_id = ?", Integer.class, qidRow);
            boolean hasOptions = optionCount != null && optionCount > 0;
            String type = mapType(str(q.get("TYPE")), hasOptions);
            String qid = q.get("QID") == null ? UUID.randomUUID().toString() : q.get("QID").toString();
            String machine = q.get("MACHINE_NAME") == null ? null : q.get("MACHINE_NAME").toString();
            if (machine == null) {
                machine = MachineNames.unique(MachineNames.fromText(str(q.get("TEXT")), pos), used);
                used.add(machine);
            }
            jdbc.update("update questions set type = ?, qid = ?, machine_name = ? where id = ?", type, qid, machine, qidRow);
            List<Map<String, Object>> opts = jdbc.queryForList(
                    "select id, text, value_code from answer_options where question_id = ? order by order_index, id", qidRow);
            Set<String> codes = new HashSet<>();
            opts.forEach(o -> {
                if (o.get("VALUE_CODE") != null) {
                    codes.add(o.get("VALUE_CODE").toString());
                }
            });
            int op = 0;
            for (Map<String, Object> o : opts) {
                op++;
                if (o.get("VALUE_CODE") == null) {
                    String code = MachineNames.unique(MachineNames.fromText(str(o.get("TEXT")), op), codes);
                    codes.add(code);
                    jdbc.update("update answer_options set value_code = ? where id = ?", code, ((Number) o.get("ID")).longValue());
                }
            }
        }
    }

    static String mapType(String legacy, boolean hasOptions) {
        if ("MULTIPLE_CHOICE".equals(legacy)) {
            // the old MULTIPLE_CHOICE meant "pick one of several"; multi-select is a new builder type
            return QuestionType.SINGLE_CHOICE.name();
        }
        QuestionType t = QuestionType.parse(legacy);
        if (t != null) {
            return t.name();
        }
        return hasOptions ? QuestionType.SINGLE_CHOICE.name() : QuestionType.SHORT_TEXT.name();
    }

    /** H2 does not advance an identity after explicit ids were inserted; MySQL does. */
    private void restartIdentities() {
        String product = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getDatabaseProductName());
        if (product == null || !product.toLowerCase().contains("h2")) {
            return;
        }
        for (String t : List.of("surveys", "survey_versions", "sections", "campaigns")) {
            Long max = jdbc.queryForObject("select coalesce(max(id), 0) from " + t, Long.class);
            jdbc.execute("ALTER TABLE " + t + " ALTER COLUMN id RESTART WITH " + ((max == null ? 0 : max) + 1));
        }
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private static boolean truthy(Object o) {
        if (o instanceof Boolean b) {
            return b;
        }
        return o instanceof Number n && n.intValue() != 0;
    }
}
