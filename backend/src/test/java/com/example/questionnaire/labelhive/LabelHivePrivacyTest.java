package com.example.questionnaire.labelhive;

import com.example.questionnaire.events.Pseudonymizer;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** What leaves for LabelHive: the answer text under a pseudonymous id, nothing that identifies a person. */
class LabelHivePrivacyTest extends LabelingFlowBase {

    static final String PEOPLE = "name,email,segment,role\nAnn Example,ann@example.com,beta,dev\nBob Example,bob@example.com,gamma,ops\n";

    /** A campaign sent to Ann and Bob that carries attributes; both answered, Ann leaving her email in the text. */
    long answeredCampaign(String extra) throws Exception {
        long list = importList(CREATOR, "People", PEOPLE).get("list").get("id").asLong();
        JsonNode c = campaign(CREATOR, extra);
        long id = c.get("id").asLong();
        sync(CREATOR, id, list);
        send(CREATOR, id, "invite");
        drain();
        submitPersonal(tokenSentTo("ann@example.com"), answers(personalForm(tokenSentTo("ann@example.com")), "Slow. Write to ann@example.com or call +44 20 7946 0958"))
                .andExpect(status().isCreated());
        submitPersonal(tokenSentTo("bob@example.com"), answers(personalForm(tokenSentTo("bob@example.com")), "Lovely"))
                .andExpect(status().isCreated());
        return id;
    }

    void assertNothingIdentifying(long campaignId) {
        String sent = HIVE.allBodies();
        assertThat(sent).doesNotContain("ann@example.com").doesNotContain("bob@example.com").doesNotContain("Ann").doesNotContain("Bob Example")
                .doesNotContain("example.com");
        for (String sid : submissionIds(campaignId)) assertThat(sent).doesNotContain(sid);
        for (Long rid : jdbc.queryForList("select id from campaign_recipients where campaign_id = ?", Long.class, campaignId)) {
            assertThat(sent).doesNotContain("\"recipientId\":" + rid).doesNotContain("recipient_id");
        }
        assertThat(sent).doesNotContain("submission").doesNotContain("respondent");
    }

    @Test
    void byDefaultNoEmailNameRecipientIdSubmissionIdOrAttributeLeaves() throws Exception {
        long id = answeredCampaign("\"carryAttributes\":true");
        labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER);

        assertNothingIdentifying(id);
        String sent = HIVE.allBodies();
        assertThat(sent).doesNotContain("beta").doesNotContain("gamma").doesNotContain("dev").doesNotContain("ops").doesNotContain("attributes");
        assertThat(sent).contains("Lovely").contains("Slow.");
        HIVE.units.get(41L).values().forEach(u -> assertThat(u.get("payload").fieldNames()).toIterable().containsExactlyInAnyOrder("text", "question"));
    }

    @Test
    void emailAndPhoneInsideAnswersAreScrubbedUnlessRedactionIsOff() throws Exception {
        long id = answeredCampaign(null);
        labeling.create(id, request(LabelPreset.SUMMARY, "why"), OWNER_USER);
        String sent = HIVE.allBodies();
        assertThat(sent).contains("[email]").contains("[phone]").doesNotContain("ann@example.com").doesNotContain("7946");

        HIVE.reset();
        jdbc.update("delete from labeling_items");
        jdbc.update("delete from labeling_runs");
        var raw = new LabelingRunService.CreateRequest(List.of("why"), LabelPreset.SUMMARY, null, null, 3, null, false, null);
        LabelingRun run = labeling.create(id, raw, OWNER_USER).get(0);
        assertThat(run.isRedact()).isFalse();
        assertThat(HIVE.allBodies()).contains("ann@example.com");
    }

    @Test
    void ownerOptInSendsOnlyTheChosenAttributeKeysAndRecordsTheChoice() throws Exception {
        long id = answeredCampaign("\"carryAttributes\":true");
        var req = new LabelingRunService.CreateRequest(List.of("why"), LabelPreset.SENTIMENT, null, null, 3, null, null, List.of("segment"));
        LabelingRun run = labeling.create(id, req, OWNER_USER).get(0);

        String sent = HIVE.allBodies();
        assertThat(sent).contains("beta").contains("gamma").doesNotContain("\"dev\"").doesNotContain("\"ops\"").doesNotContain("role");
        assertNothingIdentifying(id);
        HIVE.units.get(41L).values().forEach(u -> assertThat(u.get("payload").get("attributes").fieldNames()).toIterable().containsExactly("segment"));
        assertThat(run.isAttributesAllowed()).isTrue();
        assertThat(run.getAttributeKeys()).isEqualTo("segment");
        assertThat(run.getAllowedBy()).isEqualTo("pau_owner");
        assertThat(run.getAllowedAt()).isNotNull();
    }

    @Test
    void identityKeysAreNeverSentEvenWithOptIn() throws Exception {
        long id = answeredCampaign("\"carryAttributes\":true");
        for (String key : List.of("email", "name", "Recipient_ID", "id")) {
            var req = new LabelingRunService.CreateRequest(List.of("why"), LabelPreset.SENTIMENT, null, null, 3, null, null, List.of(key));
            assertThatThrownBy(() -> labeling.create(id, req, OWNER_USER)).hasMessageContaining("never sent");
        }
        assertThat(HIVE.requests).isEmpty();
        assertThat(LabelItemBuilder.payload("t", "q", true, Map.of("email", "a@b.c", "segment", "x"), List.of("email", "segment")).get("attributes"))
                .isEqualTo(Map.of("segment", "x"));
    }

    @Test
    void optInIsRefusedForACampaignThatDoesNotCarryAttributes() throws Exception {
        long id = answeredCampaign(null);
        var req = new LabelingRunService.CreateRequest(List.of("why"), LabelPreset.SENTIMENT, null, null, 3, null, null, List.of("segment"));
        assertThatThrownBy(() -> labeling.create(id, req, OWNER_USER)).hasMessageContaining("does not carry recipient attributes");
        assertThat(HIVE.requests).isEmpty();
        assertThat(runs.findAll()).isEmpty();
    }

    @Test
    void itemIdsAreScopedPerCampaignAndStable() {
        Pseudonymizer p = Pseudonymizer.of("salt");
        assertThat(p.item(1, "s-1", "why")).startsWith("lbl-").isEqualTo(p.item(1, "s-1", "why"));
        assertThat(p.item(1, "s-1", "why")).isNotEqualTo(p.item(2, "s-1", "why")).isNotEqualTo(p.item(1, "s-1", "other")).isNotEqualTo(p.item(1, "s-2", "why"));
        assertThat(Pseudonymizer.of("other").item(1, "s-1", "why")).isNotEqualTo(p.item(1, "s-1", "why"));
        assertThat(p.item(1, "s-1", "why")).doesNotContain("s-1").hasSizeLessThanOrEqualTo(64);
    }

    @Test
    void scrubbingHandlesCommonShapes() {
        assertThat(LabelItemBuilder.scrub("mail me: first.last+tag@sub.example.co.uk now")).isEqualTo("mail me: [email] now");
        assertThat(LabelItemBuilder.scrub("call (555) 123-4567 or +1 555 123 4567")).doesNotContain("555");
        assertThat(LabelItemBuilder.scrub("I rate it 10 out of 10 in 2026")).isEqualTo("I rate it 10 out of 10 in 2026");
        assertThat(LabelItemBuilder.scrub(null)).isEmpty();
    }
}
