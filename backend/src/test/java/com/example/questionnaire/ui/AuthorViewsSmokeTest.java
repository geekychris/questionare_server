package com.example.questionnaire.ui;

import com.example.questionnaire.lists.RecipientListService;
import com.example.questionnaire.mail.InviteService;
import com.example.questionnaire.mail.MailService;
import com.example.questionnaire.security.CurrentUser;
import com.example.questionnaire.service.CampaignRecipientService;
import com.example.questionnaire.service.CampaignService;
import com.example.questionnaire.support.CampaignFlowBase;
import com.example.questionnaire.survey.SurveyService;
import com.example.questionnaire.webhook.WebhookService;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.server.StreamResourceRegistry;
import com.vaadin.flow.server.VaadinSession;
import org.mockito.Mockito;
import com.vaadin.flow.component.grid.Grid;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Builds the author screens (campaigns, recipient lists, results, the Send &amp; track dialog) against the real
 * Spring beans and a real database with data in place. Not a browser test (the screenshots in docs/screenshots
 * come from one), but it catches constructor wiring and data-binding errors that otherwise only show on a click.
 */
class AuthorViewsSmokeTest extends CampaignFlowBase {

    @Autowired CampaignService campaigns;
    @Autowired SurveyService surveys;
    @Autowired WebhookService webhooks;
    @Autowired InviteService invites;
    @Autowired MailService mail;
    @Autowired RecipientListService lists;
    @Autowired CampaignRecipientService recipients;
    @Autowired com.example.questionnaire.labelhive.LabelingRunService labeling;

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
        UI.setCurrent(null);
    }

    /** Just enough of a UI for components that register download streams (the personal-links CSV anchor). */
    private static UI heldUi;

    private static void currentUi() {
        VaadinSession session = Mockito.mock(VaadinSession.class);
        Mockito.when(session.getResourceRegistry()).thenReturn(new StreamResourceRegistry(session));
        Mockito.when(session.hasLock()).thenReturn(true);
        UI ui = new UI();
        ui.getInternals().setSession(session);
        heldUi = ui; // Vaadin 24.9 keeps only a WeakReference to the current UI
        UI.setCurrent(ui);
    }

    private static String text(Component c) {
        return c.getElement().getTextRecursively();
    }

    @Test
    void campaignsListsResultsAndTheLaunchDialogBuildWithRealData() throws Exception {
        long list = importList(CREATOR, "Beta customers", "name,email,segment\nAnn,ann@example.com,beta\nBob,bob@example.com,gold\n")
                .get("list").get("id").asLong();
        long c = campaign(CREATOR, "\"recipientListId\":" + list).get("id").asLong();
        sync(CREATOR, c, list);
        send(CREATOR, c, "invite");
        drain();

        currentUi();
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("pau_owner", "pw", "ROLE_CREATOR"));
        CurrentUser me = CurrentUser.current();
        assertThat(me).isNotNull();

        CampaignsView view = new CampaignsView(campaigns, surveys, webhooks, invites, mail, lists, recipients);
        Grid<?> grid = (Grid<?>) view.getChildren().filter(Grid.class::isInstance).findFirst().orElseThrow();
        assertThat(grid.getListDataView().getItemCount()).isEqualTo(1);
        // the actions column comes before the long share link, so "Send & track" is never scrolled out of sight
        var headers = grid.getColumns().stream().map(col -> String.valueOf(col.getHeaderText())).collect(Collectors.toList());
        assertThat(headers.indexOf("")).isLessThan(headers.indexOf("Share link (open link)"));

        assertThat(new RecipientListsView(lists)).isNotNull();

        LaunchDialog dialog = new LaunchDialog(c, campaigns, recipients, lists, mail, me, () -> { });
        assertThat(dialog.getHeaderTitle()).startsWith("Send & track: ");
        assertThat(text(dialog)).contains("Messages", "People & sending", "Tracking & delivery log");

        ResultsView results = new ResultsView(campaigns, recipients, labeling);
        assertThat(results).isNotNull();
        results.setParameter(null, c);
        var anchors = results.getChildren().flatMap(Component::getChildren).filter(com.vaadin.flow.component.html.Anchor.class::isInstance)
                .map(a -> (com.vaadin.flow.component.html.Anchor) a).toList();
        assertThat(anchors).extracting(a -> a.getText()).containsExactly("Download CSV", "Download Parquet");
        assertThat(anchors).extracting(a -> a.getHref())
                .containsExactly("/api/campaigns/" + c + "/download?format=csv&shape=wide", "/api/campaigns/" + c + "/download?format=parquet&shape=wide");
    }

    @Test
    void anotherCreatorCannotOpenSomeoneElsesLaunchDialog() throws Exception {
        long c = campaign(CREATOR, null).get("id").asLong();
        currentUi();
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("pau_other", "pw", "ROLE_CREATOR"));
        CurrentUser other = CurrentUser.current();
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> new LaunchDialog(c, campaigns, recipients, lists, mail, other, () -> { }));
    }
}
