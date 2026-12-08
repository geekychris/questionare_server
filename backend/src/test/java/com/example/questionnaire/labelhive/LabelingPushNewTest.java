package com.example.questionnaire.labelhive;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LabelingPushNewTest extends LabelingFlowBase {

    @Test
    void sendsOnlyNewAnswersOnRunning() throws Exception {
        long id = openCampaignWith("one", "two", "three");
        LabelingRun run = labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0);
        answer(id, "four");
        answer(id, "five");
        int before = HIVE.requests.size();

        LabelingRun after = labeling.pushNew(run.getId(), OWNER_USER);

        assertThat(after.getState()).isEqualTo(LabelingRun.State.RUNNING);
        assertThat(after.getItemCount()).isEqualTo(5);
        assertThat(after.getPushedCount()).isEqualTo(5);
        assertThat(HIVE.units.get(run.getLabelhiveJobId())).hasSize(5);
        String sent = HIVE.requests.subList(before, HIVE.requests.size()).stream().map(FakeLabelHive.Request::body).reduce("", String::concat);
        assertThat(sent).contains("four", "five").doesNotContain("\"one\"").doesNotContain("two").doesNotContain("three");
    }

    @Test
    void completedRunReopensAndLabelsNewAnswers() throws Exception {
        long id = openCampaignWith("one");
        LabelingRun run = labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0);
        String ext = HIVE.units.get(41L).keySet().iterator().next();
        HIVE.label(41, ext, "{\"choice\":\"positive\"}", 1.0, 3);
        HIVE.complete(41);
        assertThat(labeling.pull(run.getId(), OWNER_USER).getState()).isEqualTo(LabelingRun.State.COMPLETED);

        answer(id, "brand new");
        assertThat(labeling.pushNew(run.getId(), OWNER_USER).getState()).isEqualTo(LabelingRun.State.RUNNING);
        String ext2 = HIVE.units.get(41L).keySet().stream().filter(k -> !k.equals(ext)).findFirst().orElseThrow();
        HIVE.label(41, ext2, "{\"choice\":\"negative\"}", 1.0, 3);
        HIVE.complete(41);
        LabelingRun done = labeling.pull(run.getId(), OWNER_USER);

        assertThat(done.getState()).isEqualTo(LabelingRun.State.COMPLETED);
        assertThat(labels.findByRunId(run.getId())).extracting(ResponseLabel::getLabelText).containsExactlyInAnyOrder("positive", "negative");
    }

    @Test
    void nothingNewMakesNoRequestAndLeavesCompletedAlone() throws Exception {
        long id = openCampaignWith("one");
        LabelingRun run = labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0);
        jdbc.update("update labeling_runs set state = 'COMPLETED' where id = ?", run.getId());
        int before = HIVE.requests.size();
        LabelingRun after = labeling.pushNew(run.getId(), OWNER_USER);
        assertThat(after.getState()).isEqualTo(LabelingRun.State.COMPLETED);
        assertThat(HIVE.requests).hasSize(before);
    }

    @Test
    void failedRunPushNewAndRetryOnlySendUnpushed() throws Exception {
        long id = openCampaignWith("one", "two");
        String two = jdbc.queryForObject("select submission_id from user_responses where text_response = 'two'", String.class);
        LabelingRun run = labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0);
        // simulate a failure after the fact: mark one item unpushed and the run FAILED
        jdbc.update("update labeling_items set pushed = false where run_id = ? and submission_id = ?", run.getId(), two);
        jdbc.update("update labeling_runs set state = 'FAILED' where id = ?", run.getId());
        int before = HIVE.requests.size();

        LabelingRun after = labeling.retry(run.getId(), OWNER_USER);

        assertThat(after.getState()).isEqualTo(LabelingRun.State.RUNNING);
        assertThat(after.getPushedCount()).isEqualTo(2);
        String sent = HIVE.requests.subList(before, HIVE.requests.size()).stream().map(FakeLabelHive.Request::body).reduce("", String::concat);
        assertThat(sent).contains("two").doesNotContain("\"one\"");
    }

    @Test
    void pushingRunIs409() throws Exception {
        long id = openCampaignWith("one");
        LabelingRun run = labeling.create(id, request(LabelPreset.SENTIMENT, "why"), OWNER_USER).get(0);
        jdbc.update("update labeling_runs set state = 'PUSHING' where id = ?", run.getId());
        assertThatThrownBy(() -> labeling.pushNew(run.getId(), OWNER_USER)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
    }
}
