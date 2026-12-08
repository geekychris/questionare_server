package com.example.questionnaire.survey;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/** Starter surveys (resources/templates/*.json, in the builder document format). */
@Component
public class TemplateCatalog {

    public static final List<String> NAMES = List.of("event_feedback", "product_feedback", "nps", "conference_session_feedback");

    private final ObjectMapper json;

    public TemplateCatalog(ObjectMapper json) {
        this.json = json;
    }

    public record Info(String name, String title, int questions) {
    }

    public List<Info> list() {
        return NAMES.stream().map(n -> {
            SurveyDocument d = load(n);
            return new Info(n, d.title(), d.allQuestions().size());
        }).toList();
    }

    /** The template document, or null when there is no such template. */
    public SurveyDocument load(String name) {
        if (name == null || !NAMES.contains(name)) {
            return null;
        }
        try (InputStream in = new ClassPathResource("templates/" + name + ".json").getInputStream()) {
            return json.readValue(in, SurveyDocument.class);
        } catch (IOException e) {
            throw new IllegalStateException("template " + name + " is unreadable", e);
        }
    }
}
