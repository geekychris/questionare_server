package com.example.questionnaire.survey;

import com.example.questionnaire.model.QuestionType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs the cases shared with the JavaScript implementation (src/test/resources/showif-cases.json). */
class ShowIfEvaluatorTest {

    static final ObjectMapper JSON = new ObjectMapper();

    static List<ShowIfEvaluator.Node> nodes(JsonNode c) {
        List<ShowIfEvaluator.Node> out = new ArrayList<>();
        for (JsonNode q : c.get("questions")) {
            ShowIf s = q.hasNonNull("showIf") ? JSON.convertValue(q.get("showIf"), ShowIf.class) : null;
            Set<String> opts = null;
            if (q.has("options")) {
                Set<String> collected = new HashSet<>();
                q.get("options").forEach(o -> collected.add(o.asText()));
                opts = collected;
            }
            out.add(new ShowIfEvaluator.Node(q.get("qid").asText(), QuestionType.valueOf(q.get("type").asText()), s, opts));
        }
        return out;
    }

    static Object answer(JsonNode v) {
        if (v.isArray()) {
            List<Object> l = new ArrayList<>();
            v.forEach(x -> l.add(answer(x)));
            return l;
        }
        return v.isNumber() ? (Object) v.numberValue() : v.asText();
    }

    @TestFactory
    Stream<DynamicTest> sharedCases() throws Exception {
        JsonNode cases;
        try (InputStream in = getClass().getResourceAsStream("/showif-cases.json")) {
            cases = JSON.readTree(in);
        }
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode c : cases) {
            tests.add(DynamicTest.dynamicTest(c.get("name").asText(), () -> {
                List<ShowIfEvaluator.Node> nodes = nodes(c);
                if (c.has("visible")) {
                    Map<String, Object> answers = new LinkedHashMap<>();
                    c.get("answers").fields().forEachRemaining(e -> answers.put(e.getKey(), answer(e.getValue())));
                    List<String> expected = new ArrayList<>();
                    c.get("visible").forEach(x -> expected.add(x.asText()));
                    assertThat(ShowIfEvaluator.visible(nodes, answers)).containsExactlyElementsOf(expected);
                }
                List<Integer> expectedErrors = new ArrayList<>();
                c.get("errors").forEach(x -> expectedErrors.add(x.asInt()));
                assertThat(ShowIfEvaluator.validate(nodes).stream().map(ShowIfEvaluator.Problem::index).toList())
                        .containsExactlyElementsOf(expectedErrors);
            }));
        }
        assertThat(tests).hasSizeGreaterThan(15);
        return tests.stream();
    }

    @Test
    void numbersNormaliseLikeText() {
        assertThat(ShowIfEvaluator.holds(new ShowIf("q", "eq", "3"), 3.0)).isTrue();
        assertThat(ShowIfEvaluator.holds(new ShowIf("q", "eq", 3), "3")).isTrue();
    }
}
