package com.example.questionnaire.ui;

import com.example.questionnaire.dto.CampaignResultsDTO;
import com.example.questionnaire.security.CurrentUser;
import com.example.questionnaire.service.CampaignService;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.html.Anchor;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.H4;
import com.vaadin.flow.component.html.ListItem;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.UnorderedList;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.BeforeEvent;
import com.vaadin.flow.router.HasUrlParameter;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.router.NotFoundException;
import jakarta.annotation.security.RolesAllowed;
import org.springframework.web.server.ResponseStatusException;

/** Answers per question: counts for choice questions, the texts for free-text ones. */
@Route(value = "campaigns/results", layout = MainLayout.class)
@PageTitle("Results | Questionnaire")
@RolesAllowed({"ADMIN", "CREATOR"})
public class ResultsView extends VerticalLayout implements HasUrlParameter<Long> {

    private final CampaignService service;
    private final com.example.questionnaire.service.CampaignRecipientService recipients;

    private final com.example.questionnaire.labelhive.LabelingRunService labeling;

    public ResultsView(CampaignService service, com.example.questionnaire.service.CampaignRecipientService recipients,
                       com.example.questionnaire.labelhive.LabelingRunService labeling) {
        this.service = service;
        this.recipients = recipients;
        this.labeling = labeling;
        setMaxWidth("60rem");
    }

    private static Anchor download(Long id, String format, String label) {
        Anchor a = new Anchor("/api/campaigns/" + id + "/download?format=" + format + "&shape=wide", label);
        a.getElement().setAttribute("download", true);
        a.getElement().getThemeList().add("button");
        a.setId("download-" + format);
        return a;
    }

    /** The labelling runs of this campaign: state, progress, and pull / retry. */
    private Div runPanel(java.util.List<com.example.questionnaire.labelhive.LabelingRun> runs, Long campaignId) {
        Div panel = new Div(new H4("LabelHive labelling"));
        panel.setId("labeling-runs");
        for (var run : runs) {
            String line = run.getQuestion() + " (" + run.getPreset().name().toLowerCase() + "): " + run.getState()
                    + ", " + run.getCompletedCount() + " of " + Math.max(0, run.getItemCount() - run.getGoldCount()) + " items done, "
                    + run.getLabeledCount() + " labelled"
                    + (run.getMeanAgreement() == null ? "" : ", agreement " + String.format("%.2f", run.getMeanAgreement()))
                    + (run.getGoldAccuracy() == null ? "" : ", gold accuracy " + String.format("%.0f%%", run.getGoldAccuracy() * 100))
                    + (run.isAttributesAllowed() ? ", sent attributes: " + run.getAttributeKeys() : "")
                    + (run.getLastError() == null ? "" : ". Last error: " + run.getLastError());
            HorizontalLayout row = new HorizontalLayout(new Paragraph(line));
            if (run.getState() == com.example.questionnaire.labelhive.LabelingRun.State.RUNNING) {
                row.add(new Button("Pull labels now", e -> {
                    try {
                        labeling.pull(run.getId(), CurrentUser.current());
                    } catch (ResponseStatusException ex) {
                        com.vaadin.flow.component.notification.Notification.show(ex.getReason());
                    }
                    setParameter(null, campaignId);
                }));
            }
            if (run.getState() == com.example.questionnaire.labelhive.LabelingRun.State.FAILED) {
                row.add(new Button("Retry", e -> {
                    labeling.retry(run.getId(), CurrentUser.current());
                    setParameter(null, campaignId);
                }));
            }
            if (run.getState() != com.example.questionnaire.labelhive.LabelingRun.State.PUSHING) {
                Button pushNew = new Button("Push new answers", e -> {
                    try {
                        var before = run.getPushedCount();
                        var after = labeling.pushNew(run.getId(), CurrentUser.current());
                        int n = after.getPushedCount() - before;
                        com.vaadin.flow.component.notification.Notification.show(n > 0 ? n + " new answers sent" : "nothing new to send");
                    } catch (ResponseStatusException ex) {
                        com.vaadin.flow.component.notification.Notification.show(ex.getReason());
                    }
                    setParameter(null, campaignId);
                });
                pushNew.setId("push-new-" + run.getId());
                row.add(pushNew);
            }
            panel.add(row);
        }
        return panel;
    }

    @Override
    public void setParameter(BeforeEvent event, Long id) {
        removeAll();
        CampaignResultsDTO r;
        try {
            r = service.getResults(id, CurrentUser.current());
        } catch (ResponseStatusException e) {
            throw new NotFoundException("Campaign not found");
        }
        add(new Button("← Campaigns", e -> UI.getCurrent().navigate(CampaignsView.class)));
        add(new H2(r.getTitle()), new Paragraph(r.getSubmissions() + " submission(s). Export: /api/campaigns/" + r.getCampaignId() + "/export"));
        // The whole campaign as one file (SURVEY-4): the same owner-or-admin check as the feed, served as an attachment.
        HorizontalLayout downloads = new HorizontalLayout(download(id, "csv", "Download CSV"), download(id, "parquet", "Download Parquet"));
        downloads.setId("downloads");
        add(downloads);
        var tracking = recipients.tracking(id, CurrentUser.current());
        if (tracking.total() > 0) {
            add(new Paragraph("Sent to " + tracking.total() + " people: " + tracking.invited() + " invited, " + tracking.started()
                    + " started, " + tracking.responded() + " answered (response rate " + Math.round(tracking.rate() * 100) + "%), "
                    + tracking.optedOut() + " opted out, " + tracking.failed() + " failed."));
        }
        java.util.Map<String, java.util.List<com.example.questionnaire.labelhive.LabelingRunService.LabeledAnswer>> labeled = java.util.Map.of();
        if (labeling.enabled()) {
            boolean carries = Boolean.TRUE.equals(service.getCampaign(id, CurrentUser.current()).getCarryAttributes());
            Button label = new Button("Label with LabelHive…", e -> new LabelWithLabelHiveDialog(id, r, carries, labeling, CurrentUser.current(),
                    () -> setParameter(null, id)).open());
            label.setId("label-with-labelhive");
            add(label);
        }
        var runList = labeling.list(id, CurrentUser.current());
        if (!runList.isEmpty()) {
            add(runPanel(runList, id));
            labeled = labeling.labeledAnswers(id, CurrentUser.current());
        }
        for (CampaignResultsDTO.QuestionResult q : r.getQuestions()) {
            Div box = new Div(new H4(q.getText() + (q.getMachineName() == null ? "" : "  [" + q.getMachineName() + "]")));
            if (q.getAverage() != null) {
                box.add(new Paragraph("Average: " + String.format("%.2f", q.getAverage())));
            }
            if (!q.getOptions().isEmpty()) {
                long total = q.getOptions().stream().mapToLong(CampaignResultsDTO.OptionCount::getCount).sum();
                UnorderedList ul = new UnorderedList();
                for (CampaignResultsDTO.OptionCount o : q.getOptions()) {
                    long pct = total == 0 ? 0 : Math.round(100.0 * o.getCount() / total);
                    ul.add(new ListItem(o.getText() + ": " + o.getCount() + " (" + pct + "%)"));
                }
                box.add(ul);
            } else if (q.getTextAnswers().isEmpty()) {
                box.add(new Paragraph("No answers yet."));
            } else {
                UnorderedList ul = new UnorderedList();
                var byText = new java.util.HashMap<String, com.example.questionnaire.labelhive.LabelingRunService.LabeledAnswer>();
                labeled.getOrDefault(q.getMachineName(), java.util.List.of()).forEach(l -> byText.putIfAbsent(l.text(), l));
                q.getTextAnswers().forEach(t -> {
                    var l = byText.get(t);
                    ul.add(new ListItem(l == null ? t : t + "  →  [" + l.label() + "]"
                            + (l.agreement() == null ? "" : " agreement " + String.format("%.2f", l.agreement()))
                            + (l.status().equals("PARTIAL") ? " (so far)" : "")));
                });
                box.add(ul);
            }
            add(box);
        }
    }
}
