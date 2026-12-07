package com.example.questionnaire.ui;

import com.example.questionnaire.dto.CampaignDTO;
import com.example.questionnaire.lists.RecipientListService;
import com.example.questionnaire.mail.MailException;
import com.example.questionnaire.mail.MailService;
import com.example.questionnaire.mail.MessageTemplates;
import com.example.questionnaire.model.MailDelivery;
import com.example.questionnaire.security.CurrentUser;
import com.example.questionnaire.service.CampaignRecipientService;
import com.example.questionnaire.service.CampaignService;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.combobox.MultiSelectComboBox;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.html.Anchor;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.tabs.Tab;
import com.vaadin.flow.component.tabs.TabSheet;
import com.vaadin.flow.component.textfield.TextArea;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.server.StreamResource;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Send a campaign to people: pick lists and options, edit the messages (with a live preview of the
 * placeholders), queue invites and reminders, download personal links, and watch tracking and the
 * delivery log. All of it goes through {@link CampaignRecipientService}, so the same owner/admin
 * rules as the API apply.
 */
class LaunchDialog extends Dialog {

    private final Long campaignId;
    private final CampaignService campaigns;
    private final CampaignRecipientService recipients;
    private final CurrentUser user;
    private final Runnable onChange;
    private final Paragraph trackingText = new Paragraph();
    private final Grid<CampaignRecipientService.DeliveryView> deliveries = new Grid<>();

    LaunchDialog(Long campaignId, CampaignService campaigns, CampaignRecipientService recipients, RecipientListService lists,
                 MailService mail, CurrentUser user, Runnable onChange) {
        this.campaignId = campaignId;
        this.campaigns = campaigns;
        this.recipients = recipients;
        this.user = user;
        this.onChange = onChange;
        CampaignDTO c = campaigns.getCampaign(campaignId, user);
        setHeaderTitle("Send & track: " + c.getName());
        setWidth("min(900px, 96vw)");

        TabSheet tabs = new TabSheet();
        tabs.add(new Tab("Messages"), messages(c));
        tabs.add(new Tab("People & sending"), people(c, lists, mail));
        tabs.add(new Tab("Tracking & delivery log"), tracking());
        add(tabs);
        getFooter().add(new Button("Close", e -> close()));
        refreshTracking();
    }

    private VerticalLayout messages(CampaignDTO c) {
        TextField subject = new TextField("Invite subject");
        subject.setWidthFull();
        subject.setPlaceholder(MessageTemplates.DEFAULT_INVITE_SUBJECT);
        subject.setValue(c.getInviteSubject() == null ? "" : c.getInviteSubject());
        TextArea body = new TextArea("Invite body");
        body.setWidthFull();
        body.setMinHeight("9em");
        body.setPlaceholder(MessageTemplates.DEFAULT_INVITE_BODY);
        body.setValue(c.getInviteBody() == null ? "" : c.getInviteBody());
        body.setHelperText("Placeholders: {{name}} {{link}} {{survey}} {{close_date}} {{unsubscribe_link}}. Plain text only; {{link}} is required.");
        TextField remSubject = new TextField("Reminder subject");
        remSubject.setWidthFull();
        remSubject.setPlaceholder(MessageTemplates.DEFAULT_REMINDER_SUBJECT);
        remSubject.setValue(c.getReminderSubject() == null ? "" : c.getReminderSubject());
        TextArea remBody = new TextArea("Reminder body");
        remBody.setWidthFull();
        remBody.setMinHeight("7em");
        remBody.setPlaceholder(MessageTemplates.DEFAULT_REMINDER_BODY);
        remBody.setValue(c.getReminderBody() == null ? "" : c.getReminderBody());
        TextField days = new TextField("Reminder days after the invite (to people who haven't answered)");
        days.setPlaceholder("3, 7");
        days.setValue(c.getReminderDays() == null ? "" : String.join(", ", c.getReminderDays().stream().map(String::valueOf).toList()));
        days.setHelperText("Up to 5 values, 1 to 60.");
        TextField thanksTitle = new TextField("Thank-you title");
        thanksTitle.setWidthFull();
        thanksTitle.setPlaceholder(MessageTemplates.DEFAULT_THANK_YOU_TITLE);
        thanksTitle.setValue(c.getThankYouTitle() == null ? "" : c.getThankYouTitle());
        TextArea thanksBody = new TextArea("Thank-you page text");
        thanksBody.setWidthFull();
        thanksBody.setPlaceholder(MessageTemplates.DEFAULT_THANK_YOU_BODY);
        thanksBody.setValue(c.getThankYouBody() == null ? "" : c.getThankYouBody());

        Checkbox open = new Checkbox("Anonymous open link works (rate-limited, with a bot check)", c.getOpenLinkEnabled() == null || c.getOpenLinkEnabled());
        Checkbox edit = new Checkbox("People may change their answers until the campaign closes", Boolean.TRUE.equals(c.getAllowEdit()));
        Checkbox carry = new Checkbox("Carry list attributes (segment, role, ...) into the responses", Boolean.TRUE.equals(c.getCarryAttributes()));

        Paragraph preview = new Paragraph();
        preview.getStyle().set("white-space", "pre-wrap").set("background", "var(--lumo-contrast-5pct)").set("padding", "0.5em");
        preview.setVisible(false);
        Button previewBtn = new Button("Preview invite", e -> {
            try {
                String b = body.isEmpty() ? MessageTemplates.DEFAULT_INVITE_BODY : body.getValue();
                String s = subject.isEmpty() ? MessageTemplates.DEFAULT_INVITE_SUBJECT : subject.getValue();
                MessageTemplates.validate("invite body", b, MessageTemplates.MAX_BODY, true);
                MessageTemplates.validate("invite subject", s, MessageTemplates.MAX_SUBJECT, false);
                Map<String, String> sample = new LinkedHashMap<>();
                sample.put("name", "Sam Sample");
                sample.put("survey", c.getName());
                sample.put("link", "https://…/r/k/<personal token>");
                sample.put("unsubscribe_link", "https://…/r/u/<token>");
                sample.put("close_date", c.getEndDate() == null ? "no closing date set" : c.getEndDate().toString());
                preview.setText("Subject: " + MessageTemplates.render(s, sample) + "\n\n"
                        + MessageTemplates.render(MessageTemplates.withUnsubscribe(b), sample));
            } catch (ResponseStatusException ex) {
                preview.setText(ex.getReason());
            }
            preview.setVisible(true);
        });
        Button save = new Button("Save messages and options", e -> {
            CampaignDTO dto = new CampaignDTO();
            dto.setInviteSubject(subject.getValue());
            dto.setInviteBody(body.getValue());
            dto.setReminderSubject(remSubject.getValue());
            dto.setReminderBody(remBody.getValue());
            dto.setThankYouTitle(thanksTitle.getValue());
            dto.setThankYouBody(thanksBody.getValue());
            dto.setOpenLinkEnabled(open.getValue());
            dto.setAllowEdit(edit.getValue());
            dto.setCarryAttributes(carry.getValue());
            try {
                dto.setReminderDays(Arrays.stream(days.getValue().split("[,\\s]+")).filter(x -> !x.isBlank()).map(Integer::valueOf).toList());
                campaigns.updateMessages(campaignId, dto, user);
                Notification.show("Saved");
                onChange.run();
            } catch (NumberFormatException ex) {
                Notification.show("Reminder days are whole numbers, like 3, 7");
            } catch (ResponseStatusException ex) {
                Notification.show(ex.getReason());
            }
        });
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        VerticalLayout v = new VerticalLayout(subject, body, previewBtn, preview, remSubject, remBody, days, thanksTitle, thanksBody, open, edit, carry, save);
        v.setPadding(false);
        return v;
    }

    private VerticalLayout people(CampaignDTO c, RecipientListService lists, MailService mail) {
        MultiSelectComboBox<RecipientListService.Summary> pick = new MultiSelectComboBox<>("Recipient lists");
        pick.setItems(lists.list(user));
        pick.setItemLabelGenerator(l -> l.name() + " (" + l.size() + ")");
        pick.setWidthFull();
        Button add = new Button("Add people from these lists", e -> {
            try {
                var r = recipients.sync(campaignId, pick.getValue().stream().map(RecipientListService.Summary::id).toList(), user);
                Notification.show(r.added() + " added (" + r.optedOut() + " opted out and will not be emailed), " + r.total() + " in total");
                refreshTracking();
            } catch (ResponseStatusException ex) {
                Notification.show(ex.getReason());
            }
        });
        Button invite = new Button("Send invites", e -> send(MailDelivery.Kind.INVITE));
        invite.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        Button reminder = new Button("Send reminder now", e -> send(MailDelivery.Kind.REMINDER));
        Anchor download = new Anchor(new StreamResource("personal-links-" + campaignId + ".csv", () -> {
            String origin = ShareLinks.origin();
            return new ByteArrayInputStream(recipients.links(campaignId, origin, user).getBytes(StandardCharsets.UTF_8));
        }), "Download personal links (CSV)");
        download.getElement().setAttribute("download", true);
        String why = mail.unavailableReason();
        Paragraph hint = new Paragraph(why == null
                ? "Emails are queued and sent in the background (throttled, retried). Everybody gets their own link; opted-out addresses are skipped."
                : "Email is not set up (" + why + "). You can still download personal links and send them from your own mailer.");
        invite.setEnabled(why == null);
        reminder.setEnabled(why == null);
        VerticalLayout v = new VerticalLayout(pick, add, hint, new HorizontalLayout(invite, reminder, download));
        v.setPadding(false);
        return v;
    }

    private VerticalLayout tracking() {
        deliveries.addColumn(CampaignRecipientService.DeliveryView::kind).setHeader("Kind").setAutoWidth(true);
        deliveries.addColumn(CampaignRecipientService.DeliveryView::to).setHeader("To").setAutoWidth(true).setFlexGrow(2);
        deliveries.addColumn(CampaignRecipientService.DeliveryView::status).setHeader("Status").setAutoWidth(true);
        deliveries.addColumn(CampaignRecipientService.DeliveryView::attempts).setHeader("Tries").setAutoWidth(true);
        deliveries.addColumn(CampaignRecipientService.DeliveryView::error).setHeader("Error").setFlexGrow(1);
        deliveries.setHeight("18em");
        Button refresh = new Button("Refresh", e -> refreshTracking());
        VerticalLayout v = new VerticalLayout(trackingText, refresh, deliveries);
        v.setPadding(false);
        return v;
    }

    private void send(MailDelivery.Kind kind) {
        try {
            var r = recipients.send(campaignId, kind, true, ShareLinks.origin(), user);
            Notification.show(r.get("queued") + " queued, " + r.get("optedOut") + " skipped as opted out");
            refreshTracking();
            onChange.run();
        } catch (MailException | ResponseStatusException ex) {
            Notification.show(ex.getMessage());
        }
    }

    private void refreshTracking() {
        var t = recipients.tracking(campaignId, user);
        trackingText.setText(t.total() + " people · " + t.invited() + " invited · " + t.started() + " started · " + t.responded()
                + " answered (" + Math.round(t.rate() * 100) + "%) · " + t.optedOut() + " opted out · " + t.failed() + " failed");
        List<CampaignRecipientService.DeliveryView> rows = recipients.deliveries(campaignId, 200, user);
        deliveries.setItems(rows);
    }
}
