package com.example.questionnaire.ui;

import com.example.questionnaire.security.CurrentUser;
import com.example.questionnaire.survey.SurveyService;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.confirmdialog.ConfirmDialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.RolesAllowed;
import org.springframework.web.server.ResponseStatusException;

/**
 * Survey list. Surveys are built and edited in the builder page ({@code /builder}); here: open it,
 * duplicate, start a campaign from a published survey, delete.
 */
@Route(value = "", layout = MainLayout.class)
@PageTitle("Surveys | Questionnaire")
@RolesAllowed({"ADMIN", "CREATOR"})
public class SurveysView extends VerticalLayout {

    private final SurveyService service;
    private final CurrentUser user;
    private final Grid<SurveyService.Summary> grid = new Grid<>(SurveyService.Summary.class, false);

    public SurveysView(SurveyService service) {
        this.service = service;
        this.user = CurrentUser.current();
        setSizeFull();

        Button create = new Button("New survey", VaadinIcon.PLUS.create(), e -> open("/builder?new"));
        create.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        HorizontalLayout top = new HorizontalLayout(new H2(user.isAdmin() ? "All surveys" : "My surveys"), create);
        top.setAlignItems(Alignment.BASELINE);

        grid.addColumn(SurveyService.Summary::title).setHeader("Title").setFlexGrow(1);
        grid.addColumn(s -> s.status().toLowerCase()).setHeader("Status").setAutoWidth(true);
        grid.addColumn(s -> "v" + s.latestVersion() + (s.publishedVersion() == null ? "" : " (published v" + s.publishedVersion() + ")"))
                .setHeader("Version").setAutoWidth(true);
        grid.addColumn(SurveyService.Summary::campaigns).setHeader("Campaigns").setAutoWidth(true);
        grid.addColumn(SurveyService.Summary::responses).setHeader("Responses").setAutoWidth(true);
        if (user.isAdmin()) {
            grid.addColumn(SurveyService.Summary::ownerName).setHeader("Owner").setAutoWidth(true);
        }
        grid.addComponentColumn(this::actions).setHeader("").setAutoWidth(true);
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES);
        grid.setSizeFull();

        add(top, new Paragraph("A survey is the questions. To send one to people, publish it and create a campaign."), grid);
        refresh();
    }

    private void refresh() {
        grid.setItems(service.list(user));
    }

    private static void open(String url) {
        UI.getCurrent().getPage().setLocation(url);
    }

    private HorizontalLayout actions(SurveyService.Summary s) {
        Button edit = new Button("Edit", e -> open("/builder?id=" + s.id()));
        Button duplicate = new Button("Duplicate", e -> {
            try {
                var copy = service.duplicate(s.id(), user);
                open("/builder?id=" + copy.id());
            } catch (ResponseStatusException ex) {
                Notification.show(ex.getReason());
            }
        });
        Button campaign = new Button("New campaign", e -> UI.getCurrent().navigate(CampaignsView.class, new com.vaadin.flow.router.QueryParameters(
                java.util.Map.of("survey", java.util.List.of(String.valueOf(s.id()))))));
        campaign.setEnabled(s.publishedVersion() != null);
        Button delete = new Button("Delete", e -> {
            ConfirmDialog d = new ConfirmDialog("Delete \"" + s.title() + "\"?",
                    "The survey, its versions" + (user.isAdmin() ? ", campaigns and all responses" : "") + " are deleted permanently.", "Delete", ev -> {
                try {
                    service.delete(s.id(), user);
                } catch (ResponseStatusException ex) {
                    Notification.show(ex.getReason());
                }
                refresh();
            });
            d.setCancelable(true);
            d.setConfirmButtonTheme("error primary");
            d.open();
        });
        delete.addThemeVariants(ButtonVariant.LUMO_ERROR);
        HorizontalLayout h = new HorizontalLayout(edit, duplicate, campaign, delete);
        for (var b : h.getChildren().toList()) {
            ((Button) b).addThemeVariants(ButtonVariant.LUMO_SMALL);
        }
        return h;
    }
}
