package com.example.questionnaire.ui;

import com.example.questionnaire.dto.CampaignResultsDTO;
import com.example.questionnaire.labelhive.GoldParser;
import com.example.questionnaire.labelhive.LabelPreset;
import com.example.questionnaire.labelhive.LabelingRun;
import com.example.questionnaire.labelhive.LabelingRunService;
import com.example.questionnaire.security.CurrentUser;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.combobox.MultiSelectComboBox;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.radiobutton.RadioButtonGroup;
import com.vaadin.flow.component.textfield.IntegerField;
import com.vaadin.flow.component.textfield.TextArea;
import com.vaadin.flow.component.textfield.TextField;
import org.springframework.web.server.ResponseStatusException;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Create a LabelHive labelling job from a campaign's text answers: the questions, the kind of label, judgments per item,
 * gold examples and instructions. Nothing but the chosen answer text goes out, under a pseudonymous id; recipient
 * attributes only when the owner ticks the opt-in. All of it goes through {@link LabelingRunService}.
 */
class LabelWithLabelHiveDialog extends Dialog {

    private static final String[] NAMES = {"Sentiment (positive / neutral / negative / mixed)", "Topic (pick every topic that applies)",
            "Span (highlight the part that mentions something)", "Free-text summary"};

    LabelWithLabelHiveDialog(Long campaignId, CampaignResultsDTO results, boolean carriesAttributes, LabelingRunService service,
                             CurrentUser user, Runnable onCreated) {
        setHeaderTitle("Label with LabelHive: " + results.getTitle());
        setWidth("min(760px, 96vw)");

        MultiSelectComboBox<String> questions = new MultiSelectComboBox<>("Questions to label");
        List<CampaignResultsDTO.QuestionResult> text = results.getQuestions().stream()
                .filter(q -> q.getMachineName() != null && q.getQuestionType() != null && q.getQuestionType().endsWith("_TEXT")).toList();
        questions.setItems(text.stream().map(CampaignResultsDTO.QuestionResult::getMachineName).toList());
        questions.setItemLabelGenerator(n -> text.stream().filter(q -> n.equals(q.getMachineName())).map(CampaignResultsDTO.QuestionResult::getText)
                .findFirst().orElse(n));
        questions.setWidthFull();
        questions.setId("lh-questions");
        questions.setHelperText("Free-text answers. One LabelHive job is created per question.");

        RadioButtonGroup<LabelPreset> preset = new RadioButtonGroup<>("What should labellers do?");
        preset.setItems(LabelPreset.values());
        preset.setItemLabelGenerator(p -> NAMES[p.ordinal()]);
        preset.setValue(LabelPreset.SENTIMENT);
        preset.setId("lh-preset");

        TextField labels = new TextField("Topics / what to highlight");
        labels.setWidthFull();
        labels.setId("lh-labels");
        labels.setPlaceholder("price, service, delivery");
        labels.setHelperText("Comma-separated. Topic: at least two. Span: what the highlighted part mentions (default: mention).");
        labels.setVisible(false);
        preset.addValueChangeListener(e -> labels.setVisible(e.getValue() == LabelPreset.TOPIC || e.getValue() == LabelPreset.SPAN));

        IntegerField judgments = new IntegerField("Judgments per item");
        judgments.setMin(1);
        judgments.setMax(20);
        judgments.setValue(3);
        judgments.setStepButtonsVisible(true);
        judgments.setId("lh-judgments");

        TextArea gold = new TextArea("Gold examples (optional)");
        gold.setWidthFull();
        gold.setMinHeight("6em");
        gold.setId("lh-gold");
        gold.setPlaceholder("Delivery was late and nobody called => negative");
        gold.setHelperText("One per line:  example text => expected answer. Labellers are checked against them. "
                + "Topic: a, b. Span: 0-8:delivery. Summary: the expected summary.");

        TextArea instructions = new TextArea("Instructions for labellers (optional)");
        instructions.setWidthFull();
        instructions.setMinHeight("5em");
        instructions.setId("lh-instructions");

        Checkbox redact = new Checkbox("Remove email addresses and phone numbers from the answers before sending", true);
        redact.setId("lh-redact");

        Checkbox attrs = new Checkbox("Also send recipient attributes to LabelHive");
        attrs.setId("lh-attrs");
        TextField attrKeys = new TextField("Attribute keys to send");
        attrKeys.setWidthFull();
        attrKeys.setPlaceholder("segment, region");
        attrKeys.setId("lh-attr-keys");
        Paragraph warn = new Paragraph("Only the keys you name are sent, with the answer text. Email address, name and recipient id are never sent. "
                + "The choice is recorded on the run.");
        attrKeys.setVisible(false);
        warn.setVisible(false);
        attrs.setVisible(carriesAttributes);
        attrs.addValueChangeListener(e -> {
            attrKeys.setVisible(e.getValue());
            warn.setVisible(e.getValue());
        });

        VerticalLayout form = new VerticalLayout(
                new Paragraph("Only the text of the chosen answers is sent, under a pseudonymous item id. No emails, names or recipient details."),
                questions, preset, labels, judgments, gold, instructions, redact, attrs, warn, attrKeys);
        form.setPadding(false);
        add(form);

        Button create = new Button("Create labelling job", e -> {
            try {
                Set<String> picked = questions.getValue();
                LabelPreset p = preset.getValue();
                List<String> labelList = labels.getValue() == null ? List.of()
                        : Arrays.stream(labels.getValue().split(",")).map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toList());
                List<String> keys = attrs.getValue() && attrKeys.getValue() != null
                        ? Arrays.stream(attrKeys.getValue().split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList() : List.of();
                if (attrs.getValue() && keys.isEmpty()) {
                    Notification.show("Name the attribute keys to send, or untick the box");
                    return;
                }
                List<LabelingRun> runs = service.create(campaignId, new LabelingRunService.CreateRequest(List.copyOf(picked), p, labelList,
                        instructions.getValue(), judgments.getValue(), GoldParser.parse(p, gold.getValue()), redact.getValue(), keys), user);
                long failed = runs.stream().filter(r -> r.getState() == LabelingRun.State.FAILED).count();
                Notification.show(failed == 0 ? runs.size() + " labelling job(s) created in LabelHive"
                        : failed + " of " + runs.size() + " could not be sent; see the run list, then retry");
                close();
                onCreated.run();
            } catch (ResponseStatusException ex) {
                Notification.show(ex.getReason() == null ? "Could not create the job" : ex.getReason());
            } catch (IllegalArgumentException ex) {
                Notification.show(ex.getMessage());
            }
        });
        create.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        create.setId("lh-create");
        getFooter().add(new Button("Cancel", e -> close()), create);
    }
}
