package com.example.questionnaire.ui;

import com.example.questionnaire.dto.CampaignDTO;
import com.example.questionnaire.lists.RecipientListService;
import com.example.questionnaire.mail.InviteService;
import com.example.questionnaire.mail.MailService;
import com.example.questionnaire.security.CurrentUser;
import com.example.questionnaire.service.CampaignService;
import com.example.questionnaire.survey.SurveyService;
import com.example.questionnaire.webhook.WebhookService;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.confirmdialog.ConfirmDialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Anchor;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.RolesAllowed;

/** Campaign list: a survey version sent to people. Share link (copy/rotate/close, email), results, webhook, upgrade, delete (admin only). */
@Route(value = "campaigns", layout = MainLayout.class)
@PageTitle("Campaigns | Questionnaire")
@RolesAllowed({"ADMIN", "CREATOR"})
public class CampaignsView extends VerticalLayout implements com.vaadin.flow.router.BeforeEnterObserver {

    private final CampaignService service;
    private final com.example.questionnaire.service.CampaignRecipientService recipients;
    private final SurveyService surveys;
    private final WebhookService webhooks;
    private final InviteService invites;
    private final MailService mail;
    private final RecipientListService lists;
    private final CurrentUser user;
    private final Grid<CampaignDTO> grid = new Grid<>(CampaignDTO.class, false);

    public CampaignsView(CampaignService service, SurveyService surveys, WebhookService webhooks, InviteService invites,
                         MailService mail, RecipientListService lists,
                         com.example.questionnaire.service.CampaignRecipientService recipients) {
        this.service = service;
        this.recipients = recipients;
        this.surveys = surveys;
        this.webhooks = webhooks;
        this.lists = lists;
        this.invites = invites;
        this.mail = mail;
        this.user = CurrentUser.current();
        setSizeFull();

        Button create = new Button("New campaign", VaadinIcon.PLUS.create(), e -> newCampaign(null));
        create.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        HorizontalLayout top = new HorizontalLayout(new H2(user.isAdmin() ? "All campaigns" : "My campaigns"), create);
        top.setAlignItems(Alignment.BASELINE);

        grid.addColumn(CampaignDTO::getName).setHeader("Campaign").setAutoWidth(true).setFlexGrow(0);
        grid.addColumn(c -> "survey " + c.getSurveyKey() + " v" + c.getSurveyVersion()
                + (c.getNewerVersionAvailable() == null ? "" : " (v" + c.getNewerVersionAvailable() + " available)")).setHeader("Survey").setAutoWidth(true);
        grid.addColumn(c -> c.isAcceptingResponses() ? "open" : "closed").setHeader("Status").setAutoWidth(true);
        grid.addColumn(c -> c.isRequireLogin() ? "sign-in" : "anyone with link").setHeader("Respondents").setAutoWidth(true);
        grid.addColumn(CampaignDTO::getResponseCount).setHeader("Responses").setAutoWidth(true);
        grid.addColumn(c -> c.getRecipientListId() == null ? "" : c.getInvitesSent() + " invited").setHeader("Invites").setAutoWidth(true);
        if (user.isAdmin()) {
            grid.addColumn(CampaignDTO::getOwnerName).setHeader("Owner").setAutoWidth(true);
        }
        // actions before the (long) share link so "Send & track" is never scrolled out of view
        grid.addComponentColumn(this::actions).setHeader("").setAutoWidth(true).setFlexGrow(0);
        grid.addComponentColumn(this::shareCell).setHeader("Share link (open link)").setAutoWidth(true).setFlexGrow(1);
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES);
        grid.setSizeFull();

        add(top, grid);
        refresh();
    }

    @Override
    public void beforeEnter(com.vaadin.flow.router.BeforeEnterEvent event) {
        event.getLocation().getQueryParameters().getSingleParameter("survey").ifPresent(s -> {
            try {
                newCampaign(Long.valueOf(s));
            } catch (NumberFormatException ignored) {
                // not a survey id
            }
        });
    }

    private void newCampaign(Long surveyId) {
        java.util.List<SurveyService.Summary> published = surveys.list(user).stream().filter(s -> s.publishedVersion() != null).toList();
        com.vaadin.flow.component.dialog.Dialog d = new com.vaadin.flow.component.dialog.Dialog();
        d.setHeaderTitle("New campaign");
        com.vaadin.flow.component.combobox.ComboBox<SurveyService.Summary> survey = new com.vaadin.flow.component.combobox.ComboBox<>("Survey (published)");
        survey.setItems(published);
        survey.setItemLabelGenerator(s -> s.title() + " (v" + s.publishedVersion() + ")");
        survey.setWidthFull();
        published.stream().filter(s -> s.id().equals(surveyId)).findFirst().ifPresent(survey::setValue);
        com.vaadin.flow.component.textfield.TextField name = new com.vaadin.flow.component.textfield.TextField("Campaign name");
        name.setWidthFull();
        com.vaadin.flow.component.checkbox.Checkbox login = new com.vaadin.flow.component.checkbox.Checkbox("Respondents must sign in");
        com.vaadin.flow.component.combobox.ComboBox<RecipientListService.Summary> list = new com.vaadin.flow.component.combobox.ComboBox<>("Send to recipient list (optional)");
        list.setItems(lists.list(user));
        list.setItemLabelGenerator(l -> l.name() + " (" + l.size() + ")");
        list.setClearButtonVisible(true);
        list.setWidthFull();
        survey.addValueChangeListener(e -> {
            if (name.isEmpty() && e.getValue() != null) {
                name.setValue(e.getValue().title());
            }
        });
        if (survey.getValue() != null) {
            name.setValue(survey.getValue().title());
        }
        d.add(new VerticalLayout(survey, name, list, login));
        Button save = new Button("Create", e -> {
            try {
                CampaignDTO dto = new CampaignDTO();
                dto.setSurveyId(survey.getValue() == null ? null : survey.getValue().id());
                dto.setName(name.getValue());
                dto.setRequireLogin(login.getValue());
                dto.setRecipientListId(list.getValue() == null ? null : list.getValue().id());
                service.createCampaign(dto, user);
                d.close();
                refresh();
            } catch (org.springframework.web.server.ResponseStatusException ex) {
                Notification.show(ex.getReason());
            }
        });
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        d.getFooter().add(new Button("Cancel", e -> d.close()), save);
        d.open();
    }

    private void refresh() {
        grid.setItems(service.getAllCampaigns(user));
    }

    private HorizontalLayout shareCell(CampaignDTO c) {
        String url = ShareLinks.absolute(c.getShareUrl());
        Anchor link = new Anchor(url, url);
        link.setTarget("_blank");
        Button copy = new Button(VaadinIcon.COPY.create(), e -> {
            UI.getCurrent().getPage().executeJs("navigator.clipboard.writeText($0)", url);
            Notification.show("Link copied");
        });
        copy.addThemeVariants(ButtonVariant.LUMO_TERTIARY_INLINE);
        copy.setTooltipText("Copy link");
        Button rotate = new Button(VaadinIcon.REFRESH.create(), e -> confirm(
                "Rotate link?", "The current link stops working immediately.", "Rotate",
                () -> service.rotateShareToken(c.getId(), user)));
        rotate.addThemeVariants(ButtonVariant.LUMO_TERTIARY_INLINE);
        rotate.setTooltipText("Rotate link (new token)");
        HorizontalLayout h = new HorizontalLayout(link, copy, rotate);
        if (mail.isEnabled() && c.isAcceptingResponses()) {
            Button email = new Button(VaadinIcon.ENVELOPE_O.create(), e -> new InviteDialog(
                    c, invites, lists, user, mail.properties().getMaxRecipients()).open());
            email.addThemeVariants(ButtonVariant.LUMO_TERTIARY_INLINE);
            email.setTooltipText("Email the link");
            email.setAriaLabel("Email the link");
            h.add(email);
        }
        h.setAlignItems(Alignment.CENTER);
        return h;
    }

    private HorizontalLayout actions(CampaignDTO c) {
        Button webhook = new Button("Webhook", e -> {
            com.vaadin.flow.component.dialog.Dialog d = new com.vaadin.flow.component.dialog.Dialog(new WebhookPanel(webhooks, user, c.getId()));
            d.setWidth("min(720px, 95vw)");
            d.open();
        });
        Button results = new Button("Results", e -> UI.getCurrent().navigate(ResultsView.class, c.getId()));
        Button toggle = new Button(c.isActive() ? "Close" : "Reopen", e -> {
            service.setOpen(c.getId(), !c.isActive(), user);
            refresh();
        });
        Button launch = new Button("Send & track", e -> new LaunchDialog(c.getId(), service, recipients, lists, mail, user, this::refresh).open());
        HorizontalLayout h = new HorizontalLayout(launch, results, toggle, webhook);
        if (c.getNewerVersionAvailable() != null) {
            h.add(new Button("Upgrade to v" + c.getNewerVersionAvailable(), e -> confirm("Upgrade to v" + c.getNewerVersionAvailable() + "?",
                    "New answers use the newer version; existing answers keep theirs.", "Upgrade", () -> service.upgrade(c.getId(), null, user))));
        }
        if (user.isAdmin()) {
            Button delete = new Button("Delete", e -> confirm("Delete \"" + c.getName() + "\"?",
                    "The campaign and its responses are deleted permanently (the survey stays).", "Delete",
                    () -> service.deleteCampaign(c.getId(), user)));
            delete.addThemeVariants(ButtonVariant.LUMO_ERROR);
            h.add(delete);
        }
        for (var b : h.getChildren().toList()) {
            ((Button) b).addThemeVariants(ButtonVariant.LUMO_SMALL);
        }
        return h;
    }

    private void confirm(String header, String text, String action, Runnable run) {
        ConfirmDialog d = new ConfirmDialog(header, text, action, e -> {
            run.run();
            refresh();
        });
        d.setCancelable(true);
        d.setConfirmButtonTheme("error primary");
        d.open();
    }
}
