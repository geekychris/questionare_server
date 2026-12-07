package com.example.questionnaire.support;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The SURVEY-3 upgrade and author flow on a database that held the previous schema: Hibernate
 * (ddl-auto=update) must add the new columns and tables to populated tables, the unique constraints
 * must hold, and the whole flow (import, campaign, sync, send, personal link, answer, tracking) must work.
 * Run on H2 in MySQL mode (always) and on a real MySQL (where Docker exists).
 */
public abstract class CampaignScenario extends CampaignFlowBase {

    private static Integer oldEntries;
    private static Object oldAttributes;
    private static Object oldCampaignOpenLink;

    @Override
    protected void beforeClean() {
        if (oldEntries == null) {
            oldEntries = jdbc.queryForObject("select count(*) from recipient_list_entries where email = 'old@example.com'", Integer.class);
            oldCampaignOpenLink = jdbc.queryForList("select open_link_enabled from campaigns where id = 9001").get(0).get("open_link_enabled");
            oldAttributes = jdbc.queryForList("select attributes from recipient_list_entries where email = 'old@example.com'").get(0).get("attributes");
        }
    }

    @Test
    void upgradedSchemaKeepsOldRowsEnforcesConstraintsAndRunsTheWholeFlow() throws Exception {
        // old rows survived the upgrade and read back with the new column empty
        assertThat(oldEntries).isEqualTo(1);
        assertThat(oldAttributes).isNull();
        // a campaign that existed before keeps its open link (it relied on it); a new one starts with it off
        assertThat(oldCampaignOpenLink).isEqualTo(true);
        JsonNode fresh = campaignWithDefaults(CREATOR);
        assertThat(fresh.get("openLinkEnabled").asBoolean()).isFalse();
        mvc.perform(get("/r/" + fresh.get("shareToken").asText())).andExpect(status().isNotFound());
        for (String col : List.of("invite_body", "reminder_days", "open_link_enabled", "allow_edit", "carry_attributes")) {
            assertThat(jdbc.queryForObject("select count(*) from information_schema.columns where lower(table_name) = 'campaigns' and lower(column_name) = ?",
                    Integer.class, col)).as(col).isEqualTo(1);
        }
        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns where lower(table_name) = 'user_responses' and lower(column_name) in ('recipient_id','updated_at')",
                Integer.class)).isEqualTo(2);

        long list = importList(CREATOR, "People", "name,email,segment\nAnn,ann@example.com,beta\nBob,bob@example.com,gamma\n").get("list").get("id").asLong();
        JsonNode c = campaign(CREATOR, "\"carryAttributes\":true,\"reminderDays\":[3]");
        long id = c.get("id").asLong();
        assertThat(c.get("openLinkEnabled").asBoolean()).isTrue();
        sync(CREATOR, id, list);
        send(CREATOR, id, "invite");
        assertThat(drain()).isEqualTo(2);
        String token = tokenSentTo("ann@example.com");
        JsonNode form = personalForm(token);
        saveDraft(token, "{\"answers\":[]}").andExpect(status().isOk());
        submitPersonal(token, answers(form, "good")).andExpect(status().isCreated());
        submitPersonal(token, answers(form, "good")).andExpect(status().isConflict());
        mvc.perform(get("/api/campaigns/" + id + "/tracking").with(CREATOR)).andExpect(status().isOk())
                .andExpect(jsonPath("$.responded").value(1)).andExpect(jsonPath("$.invited").value(2));
        String csv = mvc.perform(get("/api/campaigns/" + id + "/export").with(CREATOR)).andReturn().getResponse().getContentAsString();
        assertThat(csv).contains("attr_segment").contains("beta").doesNotContain("ann@example.com");

        // unique constraints hold
        assertThatThrownBy(() -> jdbc.update("insert into campaign_recipients (campaign_id, email, status, reminder_count, created_at) values (?, 'ann@example.com', 'PENDING', 0, now())", id))
                .isInstanceOf(DataIntegrityViolationException.class);
        String hash = jdbc.queryForObject("select token_hash from recipient_tokens limit 1", String.class);
        assertThatThrownBy(() -> jdbc.update("insert into recipient_tokens (recipient_id, token_hash, purpose, issued_at) values (1, ?, 'SURVEY', now())", hash))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("insert into email_suppressions (email, created_at) values ('a@example.com', now()), ('a@example.com', now())"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
