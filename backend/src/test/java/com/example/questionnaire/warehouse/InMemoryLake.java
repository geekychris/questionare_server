package com.example.questionnaire.warehouse;

import com.example.questionnaire.warehouse.WarehouseTables.Table;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** The warehouse's semantics in memory, so sink logic can be checked without Trino. */
class InMemoryLake implements LakeWriter {

    final Map<String, ResponseRow> responses = new LinkedHashMap<>();
    final List<AnswerRow> answers = new ArrayList<>();
    final Map<String, Map<String, Map<String, Object>>> dims = new LinkedHashMap<>();
    int ensureCalls;
    int writes;
    /** Throw this after the responses are written but before their answers are (a crash mid-batch). */
    RuntimeException failOnReplaceAnswers;

    @Override
    public void ensureSchema() {
        ensureCalls++;
    }

    @Override
    public Map<String, String> hashes(Table t) {
        Map<String, String> out = new LinkedHashMap<>();
        dims.getOrDefault(t.name(), Map.of()).forEach((k, r) -> out.put(k, String.valueOf(r.get("row_hash"))));
        return out;
    }

    @Override
    public void upsert(Table t, List<Map<String, Object>> rows) {
        writes++;
        for (Map<String, Object> r : rows) {
            dims.computeIfAbsent(t.name(), k -> new LinkedHashMap<>()).put(DimensionSync.key(t, r), new LinkedHashMap<>(r));
        }
    }

    @Override
    public Map<String, Integer> revisions(Collection<String> ids) {
        Map<String, Integer> out = new LinkedHashMap<>();
        ids.forEach(i -> { if (responses.containsKey(i)) out.put(i, responses.get(i).revision()); });
        return out;
    }

    @Override
    public void upsertResponses(List<ResponseRow> rows) {
        writes++;
        for (ResponseRow r : rows) {
            ResponseRow cur = responses.get(r.responseId());
            if (cur == null || r.revision() > cur.revision()) {
                responses.put(r.responseId(), r);
            }
        }
    }

    @Override
    public void replaceAnswers(Collection<String> ids, List<AnswerRow> rows) {
        if (failOnReplaceAnswers != null) {
            throw failOnReplaceAnswers;
        }
        writes++;
        answers.removeIf(a -> ids.contains(a.responseId()));
        answers.addAll(rows);
    }

    /** question -> value of one response's answers. */
    Map<String, String> answersOf(String responseId) {
        return answers.stream().filter(a -> a.responseId().equals(responseId))
                .collect(Collectors.toMap(AnswerRow::question, a -> String.valueOf(a.value()), (a, b) -> a + "," + b, LinkedHashMap::new));
    }
}
