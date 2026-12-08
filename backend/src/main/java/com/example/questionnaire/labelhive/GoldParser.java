package com.example.questionnaire.labelhive;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

/**
 * Gold examples as the wizard takes them, one per line: {@code example text => expected answer}.
 * Sentiment: {@code positive}. Topic: {@code price, service}. Summary: the expected summary.
 * Span: {@code 0-12:delivery; 20-30:price} (character offsets and the label).
 */
public final class GoldParser {

    private static final ObjectMapper JSON = new ObjectMapper();

    private GoldParser() {
    }

    public static List<LabelingRunService.GoldInput> parse(LabelPreset preset, String text) {
        List<LabelingRunService.GoldInput> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        int n = 0;
        for (String line : text.split("\\R")) {
            n++;
            if (line.isBlank()) {
                continue;
            }
            int i = line.lastIndexOf("=>");
            if (i < 0) {
                throw new IllegalArgumentException("gold line " + n + ": use  example text => expected answer");
            }
            String example = line.substring(0, i).trim();
            String expected = line.substring(i + 2).trim();
            if (example.isEmpty() || expected.isEmpty()) {
                throw new IllegalArgumentException("gold line " + n + ": both the example and the answer are needed");
            }
            out.add(new LabelingRunService.GoldInput(null, example, answer(preset, expected, n)));
        }
        return out;
    }

    static com.fasterxml.jackson.databind.JsonNode answer(LabelPreset preset, String expected, int line) {
        ObjectNode a = JSON.createObjectNode();
        switch (preset) {
            case SENTIMENT -> a.put("choice", expected.toLowerCase(java.util.Locale.ROOT));
            case TOPIC -> {
                ArrayNode arr = a.putArray("choices");
                for (String s : expected.split(",")) {
                    if (!s.isBlank()) {
                        arr.add(s.trim());
                    }
                }
            }
            case SUMMARY -> a.put("text", expected);
            case SPAN -> {
                ArrayNode arr = a.putArray("spans");
                for (String part : expected.split(";")) {
                    if (part.isBlank()) {
                        continue;
                    }
                    String[] p = part.trim().split(":", 2);
                    String[] range = p[0].split("-");
                    if (p.length != 2 || range.length != 2) {
                        throw new IllegalArgumentException("gold line " + line + ": a span is  start-end:label");
                    }
                    try {
                        arr.addObject().put("start", Integer.parseInt(range[0].trim())).put("end", Integer.parseInt(range[1].trim()))
                                .put("label", p[1].trim());
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException("gold line " + line + ": span offsets must be numbers");
                    }
                }
            }
        }
        return a;
    }
}
