package com.example.questionnaire.labelhive;

import com.example.questionnaire.lists.SuppressionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LabelingOptOutTest extends LabelingFlowBase {

    @Autowired SuppressionService suppression;

    @Test
    void optedOutRecipientAnswerIsNotPushed() throws Exception {
        long id = openCampaignWith();
        String a = answer(id, "answer from A");
        String b = answer(id, "answer from B");
        String c = answer(id, "answer from C");
        answer(id, "anonymous answer");
        asRecipient(id, a, "a@example.com", "RESPONDED");
        asRecipient(id, b, "b@example.com", "RESPONDED");
        asRecipient(id, c, "c@example.com", "OPTED_OUT");
        suppression.add("  B@Example.com ", "test", "test");     // after answering, case and spaces differ

        LabelingRun run = labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0);

        assertThat(run.getItemCount()).isEqualTo(2);
        assertThat(items.findByRunId(run.getId())).extracting(LabelingItem::getSubmissionId)
                .containsExactlyInAnyOrder(a, jdbc.queryForObject("select submission_id from user_responses where text_response = 'anonymous answer'", String.class));
        assertThat(HIVE.allBodies()).contains("answer from A", "anonymous answer").doesNotContain("answer from B").doesNotContain("answer from C");
    }

    @Test
    void laterOptOutIsSkippedOnPushNewAndRetry() throws Exception {
        long id = openCampaignWith();
        String a = answer(id, "answer from A");
        String b = answer(id, "answer from B");
        asRecipient(id, a, "a@example.com", "RESPONDED");
        asRecipient(id, b, "b@example.com", "RESPONDED");
        LabelingRun run = labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0);
        assertThat(run.getPushedCount()).isEqualTo(2);

        String c = answer(id, "later answer from C");
        asRecipient(id, c, "c@example.com", "RESPONDED");
        suppression.add("b@example.com", "test", "test");
        suppression.add("c@example.com", "test", "test");
        jdbc.update("update labeling_items set pushed = false where run_id = ? and submission_id = ?", run.getId(), b);
        LabelingRun after = labeling.pushNew(run.getId(), OWNER_USER);

        assertThat(after.getItemCount()).isEqualTo(2);
        assertThat(after.getPushedCount()).isEqualTo(1);
        assertThat(HIVE.requests.get(HIVE.requests.size() - 1).body()).doesNotContain("later answer from C");
        assertThat(items.findByRunId(run.getId())).extracting(LabelingItem::getSubmissionId).doesNotContain(c);
    }

    @Test
    void draftsStayExcluded() throws Exception {
        long id = openCampaignWith();
        jdbc.update("insert into campaign_recipients (campaign_id, email, status, reminder_count, created_at, draft_json) values (?, 'd@example.com', 'STARTED', 0, now(), ?)",
                id, "{\"why\":\"a draft answer\"}");
        assertThatThrownBy(() -> labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("no answers");
        assertThat(HIVE.allBodies()).doesNotContain("a draft answer");
    }

    @Test
    void anonymousOpenLinkAnswersStayIncluded() throws Exception {
        long id = openCampaignWith("open one", "open two");
        String s = answer(id, "suppressed one");
        asRecipient(id, s, "x@example.com", "RESPONDED");
        suppression.add("x@example.com", "test", "test");
        LabelingRun run = labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0);
        assertThat(run.getItemCount()).isEqualTo(2);
        assertThat(HIVE.allBodies()).contains("open one", "open two").doesNotContain("suppressed one");
    }
}
