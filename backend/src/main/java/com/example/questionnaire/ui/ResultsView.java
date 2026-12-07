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

    public ResultsView(CampaignService service, com.example.questionnaire.service.CampaignRecipientService recipients) {
        this.service = service;
        this.recipients = recipients;
        setMaxWidth("60rem");
    }

    private static Anchor download(Long id, String format, String label) {
        Anchor a = new Anchor("/api/campaigns/" + id + "/download?format=" + format + "&shape=wide", label);
        a.getElement().setAttribute("download", true);
        a.getElement().getThemeList().add("button");
        a.setId("download-" + format);
        return a;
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
                q.getTextAnswers().forEach(t -> ul.add(new ListItem(t)));
                box.add(ul);
            }
            add(box);
        }
    }
}
