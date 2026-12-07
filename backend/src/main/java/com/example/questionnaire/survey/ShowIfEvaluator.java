package com.example.questionnaire.survey;

import com.example.questionnaire.model.QuestionType;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Show-if rules, evaluated identically here and in respondent/showif.js (both run the cases in
 * src/test/resources/showif-cases.json). A question is visible when it has no rule, or its parent
 * is visible and the rule holds. Hidden questions are neither required nor stored.
 */
public final class ShowIfEvaluator {

    public static final Set<String> OPS = Set.of("eq", "neq", "in", "answered");

    /** A question as the evaluator sees it. {@code optionValues} is null when not known (skip the check). */
    public record Node(String qid, QuestionType type, ShowIf showIf, Set<String> optionValues) {
        public Node(String qid, QuestionType type, ShowIf showIf) {
            this(qid, type, showIf, null);
        }
    }

    private ShowIfEvaluator() {
    }

    /** The qids of visible questions. {@code answers} maps qid → String | Number | Collection. */
    public static Set<String> visible(List<Node> nodes, Map<String, ?> answers) {
        Set<String> visible = new LinkedHashSet<>();
        for (Node n : nodes) {
            ShowIf c = n.showIf();
            if (c == null || c.qid() == null) {
                visible.add(n.qid());
            } else if (visible.contains(c.qid()) && holds(c, answers.get(c.qid()))) {
                visible.add(n.qid());
            }
        }
        return visible;
    }

    public static boolean holds(ShowIf c, Object answer) {
        List<String> have = strings(answer);
        String op = c.op() == null ? "" : c.op();
        return switch (op) {
            case "answered" -> !have.isEmpty();
            case "eq" -> have.contains(norm(c.value()));
            case "neq" -> !have.contains(norm(c.value()));
            case "in" -> {
                List<String> want = strings(c.value());
                yield have.stream().anyMatch(want::contains);
            }
            default -> false;
        };
    }

    /** Problems with the rules as a list of {index, message}; empty when all are fine. */
    public static List<Problem> validate(List<Node> nodes) {
        List<Problem> out = new ArrayList<>();
        Map<String, Integer> position = new HashMap<>();
        Map<String, Node> byQid = new HashMap<>();
        for (int i = 0; i < nodes.size(); i++) {
            position.put(nodes.get(i).qid(), i);
            byQid.put(nodes.get(i).qid(), nodes.get(i));
        }
        for (int i = 0; i < nodes.size(); i++) {
            Node n = nodes.get(i);
            ShowIf c = n.showIf();
            if (c == null) {
                continue;
            }
            if (c.qid() == null || !position.containsKey(c.qid())) {
                out.add(new Problem(i, "show-if refers to an unknown question"));
                continue;
            }
            if (c.qid().equals(n.qid())) {
                out.add(new Problem(i, "show-if cannot refer to the question itself"));
                continue;
            }
            if (position.get(c.qid()) > i) {
                out.add(new Problem(i, "show-if must refer to an earlier question"));
                continue;
            }
            Node parent = byQid.get(c.qid());
            if (c.op() == null || !OPS.contains(c.op())) {
                out.add(new Problem(i, "show-if operator must be one of eq, neq, in, answered"));
                continue;
            }
            boolean valued = parent.type().isChoice() || parent.type() == QuestionType.YES_NO
                    || parent.type() == QuestionType.RATING || parent.type() == QuestionType.NPS;
            if (!c.op().equals("answered") && !valued) {
                out.add(new Problem(i, "show-if on a " + parent.type() + " question can only test 'answered'"));
                continue;
            }
            if (!c.op().equals("answered")) {
                List<String> vals = c.op().equals("in") ? strings(c.value()) : List.of(norm(c.value()));
                if (vals.isEmpty() || vals.stream().anyMatch(String::isEmpty)) {
                    out.add(new Problem(i, "show-if needs a value"));
                } else if (parent.type() == QuestionType.YES_NO && !vals.stream().allMatch(v -> v.equals("yes") || v.equals("no"))) {
                    out.add(new Problem(i, "show-if value for a yes/no question must be yes or no"));
                } else if (parent.optionValues() != null && parent.type().isChoice()
                        && !parent.optionValues().containsAll(vals)) {
                    out.add(new Problem(i, "show-if value is not one of the options of the referenced question"));
                }
            }
        }
        return out;
    }

    public record Problem(int index, String message) {
    }

    /** Answer or rule value as a list of normalised strings. */
    static List<String> strings(Object v) {
        List<String> out = new ArrayList<>();
        if (v == null) {
            return out;
        }
        if (v instanceof Collection<?> col) {
            for (Object o : col) {
                String s = norm(o);
                if (!s.isEmpty()) {
                    out.add(s);
                }
            }
            return out;
        }
        String s = norm(v);
        if (!s.isEmpty()) {
            out.add(s);
        }
        return out;
    }

    static String norm(Object v) {
        if (v == null) {
            return "";
        }
        if (v instanceof Number n) {
            double d = n.doubleValue();
            return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
        }
        return v.toString().trim();
    }

    /** Helper for callers: the set of qids of a node list. */
    public static Set<String> qids(List<Node> nodes) {
        Set<String> s = new HashSet<>();
        nodes.forEach(n -> s.add(n.qid()));
        return s;
    }
}
