package com.example.questionnaire.labelhive;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LabelHiveClientTest {

    FakeLabelHive hive;
    LabelHiveProperties props;
    LabelHiveClient client;

    @BeforeEach
    void start() throws Exception {
        hive = new FakeLabelHive();
        props = new LabelHiveProperties();
        props.setEnabled(true);
        props.setBaseUrl(hive.url() + "/");
        props.setToken(FakeLabelHive.TOKEN);
        props.setRetryBackoffMillis(1);
        props.setTimeoutMillis(2000);
        client = new LabelHiveClient(props);
    }

    @AfterEach
    void stop() {
        hive.close();
    }

    List<Map<String, Object>> units(int n) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < n; i++) out.add(LabelItemBuilder.unit("lbl-" + i, Map.of("text", "t" + i), null));
        return out;
    }

    @Test
    void createJobPostsTheDefinitionWithTheBearerToken() {
        long id = client.createJob(new LinkedHashMap<>(Map.of("name", "n", "templateType", "FREE_TEXT")));
        assertThat(id).isEqualTo(41);
        FakeLabelHive.Request r = hive.requests.get(0);
        assertThat(r.method()).isEqualTo("POST");
        assertThat(r.path()).isEqualTo("/api/jobs");
        assertThat(r.auth()).isEqualTo("Bearer " + FakeLabelHive.TOKEN);
        assertThat(r.body()).contains("\"templateType\":\"FREE_TEXT\"");
    }

    @Test
    void bulkImportIsSentInChunksAndIsIdempotent() {
        props.setChunkSize(2);
        long job = client.createJob(Map.of("name", "n"));
        Map<String, Object> first = client.bulkImport(job, units(5));
        assertThat(first).containsEntry("created", 5);
        assertThat(hive.requests.stream().filter(r -> r.path().endsWith("/units/bulk"))).hasSize(3);
        assertThat(hive.requests.get(1).path()).isEqualTo("/api/jobs/" + job + "/units/bulk");
        Map<String, Object> again = client.bulkImport(job, units(5));
        assertThat(again).containsEntry("created", 0).containsEntry("unchanged", 5);
        assertThat(hive.units.get(job)).hasSize(5);
    }

    @Test
    void resultsArePagedAndMergedAndProgressIsOneItem() {
        long job = client.createJob(Map.of("name", "n"));
        client.bulkImport(job, units(5));
        hive.label(job, "lbl-3", "{\"choice\":\"positive\"}", 1.0, 3);
        JsonNode all = client.resultsAll(job);
        assertThat(all.get("items")).hasSize(5);
        assertThat(hive.requests.stream().filter(r -> r.path().contains("/results"))).hasSizeGreaterThan(0);
        props.setChunkSize(500);
        JsonNode one = client.progress(job);
        assertThat(one.get("items")).hasSize(1);
        assertThat(hive.requests.get(hive.requests.size() - 1).path()).isEqualTo("/api/jobs/" + job + "/results?limit=1");
        JsonNode paged = client.results(job, null, 2);
        assertThat(paged.get("items")).hasSize(2);
        assertThat(paged.get("nextCursor").isNull()).isFalse();
        JsonNode next = client.results(job, paged.get("nextCursor").asLong(), 2);
        assertThat(next.get("items").get(0).get("externalId").asText()).isEqualTo("lbl-2");
        assertThat(all.get("items").get(3).get("consensus").get("choice").asText()).isEqualTo("positive");
    }

    @Test
    void aServerErrorIsRetriedThenSucceeds() {
        hive.failures = 2;
        hive.failStatus = 503;
        assertThat(client.createJob(Map.of("name", "n"))).isEqualTo(41);
        assertThat(hive.requests).hasSize(3);
    }

    @Test
    void persistentServerErrorBecomesLabelHiveExceptionWithoutTheToken() {
        hive.failures = 100;
        assertThatThrownBy(() -> client.createJob(Map.of("name", "n")))
                .isInstanceOf(LabelHiveException.class)
                .satisfies(e -> {
                    assertThat(((LabelHiveException) e).status()).isEqualTo(503);
                    assertThat(e.getMessage()).doesNotContain(FakeLabelHive.TOKEN).contains("503");
                });
        assertThat(hive.requests).hasSize(props.getMaxAttempts());
    }

    @Test
    void aClientErrorIsNotRetried() {
        props.setToken("lh_wrong");
        assertThatThrownBy(() -> client.createJob(Map.of("name", "n"))).isInstanceOf(LabelHiveException.class)
                .satisfies(e -> {
                    assertThat(((LabelHiveException) e).status()).isEqualTo(401);
                    assertThat(e.getMessage()).doesNotContain("lh_wrong");
                });
        assertThat(hive.requests).hasSize(1);
    }

    @Test
    void aSlowServerTimesOut() {
        props.setTimeoutMillis(150);
        props.setMaxAttempts(1);
        hive.delayMillis = 1500;
        long t0 = System.currentTimeMillis();
        assertThatThrownBy(() -> client.createJob(Map.of("name", "n"))).isInstanceOf(LabelHiveException.class)
                .hasMessageContaining("timed out");
        assertThat(System.currentTimeMillis() - t0).isLessThan(1400);
    }

    @Test
    void notConfiguredIsRefusedBeforeAnyRequest() {
        props.setToken("");
        assertThatThrownBy(() -> client.createJob(Map.of())).isInstanceOf(LabelHiveException.class).hasMessageContaining("not configured");
        assertThat(hive.requests).isEmpty();
    }

    @Test
    void theTokenCanComeFromAFileAndIsReadEachTime(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.nio.file.Path f = dir.resolve("token");
        java.nio.file.Files.writeString(f, "lh_old\n");
        props.setToken("");
        props.setTokenFile(f.toString());
        assertThatThrownBy(() -> client.createJob(Map.of())).isInstanceOf(LabelHiveException.class);
        java.nio.file.Files.writeString(f, FakeLabelHive.TOKEN + "\n");
        assertThat(client.createJob(Map.of("name", "n"))).isPositive();
    }
}
