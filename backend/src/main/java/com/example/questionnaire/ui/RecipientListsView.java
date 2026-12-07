package com.example.questionnaire.ui;

import com.example.questionnaire.lists.RecipientListService;
import com.example.questionnaire.lists.RecipientListService.Detail;
import com.example.questionnaire.lists.RecipientListService.Summary;
import com.example.questionnaire.security.CurrentUser;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.confirmdialog.ConfirmDialog;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextArea;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.RolesAllowed;
import org.springframework.web.server.ResponseStatusException;

import java.time.format.DateTimeFormatter;

/** Recipient lists: named address lists to email survey links to (README "Recipient lists"). */
@Route(value = "lists", layout = MainLayout.class)
@PageTitle("Recipient lists | Questionnaire")
@RolesAllowed({"ADMIN", "CREATOR"})
public class RecipientListsView extends VerticalLayout {

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final RecipientListService lists;
    private final CurrentUser user;
    private final Grid<Summary> grid = new Grid<>();

    public RecipientListsView(RecipientListService lists) {
        this.lists = lists;
        this.user = CurrentUser.current();
        setSizeFull();

        Button create = new Button("New list", VaadinIcon.PLUS.create(), e -> edit(null));
        create.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        HorizontalLayout top = new HorizontalLayout(new H2(user.isAdmin() ? "All recipient lists" : "My recipient lists"), create);
        top.setAlignItems(Alignment.BASELINE);

        grid.addColumn(Summary::name).setHeader("Name").setFlexGrow(1);
        grid.addColumn(Summary::size).setHeader("Addresses").setAutoWidth(true);
        if (user.isAdmin()) {
            grid.addColumn(Summary::ownerName).setHeader("Owner").setAutoWidth(true);
        }
        grid.addColumn(s -> s.updatedAt() == null ? "" : WHEN.format(s.updatedAt())).setHeader("Updated").setAutoWidth(true);
        grid.addComponentColumn(this::actions).setAutoWidth(true).setFlexGrow(0);
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES);
        grid.setSizeFull();

        add(top, new Paragraph("Use a list from a campaign's \"Email the link\" dialog, or from the API with listIds."), grid);
        refresh();
    }

    private void refresh() {
        grid.setItems(lists.list(user));
    }

    private HorizontalLayout actions(Summary s) {
        Button edit = new Button("Edit", e -> edit(s.id()));
        Button delete = new Button("Delete", e -> {
            ConfirmDialog d = new ConfirmDialog("Delete \"" + s.name() + "\"?",
                    "The list is deleted. Surveys already sent are not affected.", "Delete", ev -> {
                lists.delete(s.id(), user);
                refresh();
            });
            d.setCancelable(true);
            d.setConfirmButtonTheme("error primary");
            d.open();
        });
        delete.addThemeVariants(ButtonVariant.LUMO_ERROR);
        edit.addThemeVariants(ButtonVariant.LUMO_SMALL);
        delete.addThemeVariants(ButtonVariant.LUMO_SMALL);
        return new HorizontalLayout(edit, delete);
    }

    /** One row of the editable member table. */
    static final class Row {
        String name = "";
        String email = "";
        String attrs = "";
        boolean optedOut;
    }

    private static String attrText(java.util.Map<String, String> m) {
        return m == null ? "" : m.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(java.util.stream.Collectors.joining("; "));
    }

    private static java.util.Map<String, String> attrMap(String text) {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        for (String part : text.split(";")) {
            int i = part.indexOf('=');
            if (i > 0) out.put(part.substring(0, i).trim(), part.substring(i + 1).trim());
        }
        return out;
    }

    /**
     * Create (id null) or edit a list: a name, then either paste or upload CSV (name,email + any attribute columns,
     * with a preview of what will be imported and which rows are wrong) or edit the members in a table.
     */
    private void edit(Long id) {
        Detail current = id == null ? null : lists.get(id, user);
        Dialog d = new Dialog();
        d.setHeaderTitle(current == null ? "New recipient list" : "Edit " + current.name());
        d.setWidth("min(900px, 96vw)");
        TextField name = new TextField("Name");
        name.setMaxLength(RecipientListService.MAX_NAME);
        name.setWidthFull();

        java.util.List<Row> rows = new java.util.ArrayList<>();
        Grid<Row> table = new Grid<>();
        table.setHeight("22em");
        table.addComponentColumn(r -> field(r.name, v -> r.name = v)).setHeader("Name").setFlexGrow(1);
        table.addComponentColumn(r -> field(r.email, v -> r.email = v)).setHeader("Email").setFlexGrow(1);
        table.addComponentColumn(r -> {
            TextField f = field(r.attrs, v -> r.attrs = v);
            f.setPlaceholder("segment=beta; role=dev");
            return f;
        }).setHeader("Attributes (key=value; ...)").setFlexGrow(2);
        table.addComponentColumn(r -> {
            com.vaadin.flow.component.html.Span badge = new com.vaadin.flow.component.html.Span(r.optedOut ? "opted out" : "");
            badge.getElement().getThemeList().add(r.optedOut ? "badge error" : "badge");
            return badge;
        }).setHeader("").setAutoWidth(true);
        table.addComponentColumn(r -> {
            Button del = new Button(VaadinIcon.TRASH.create(), e -> {
                rows.remove(r);
                table.getDataProvider().refreshAll();
            });
            del.addThemeVariants(ButtonVariant.LUMO_TERTIARY_INLINE, ButtonVariant.LUMO_ERROR);
            del.setAriaLabel("Delete row");
            return del;
        }).setHeader("").setAutoWidth(true).setFlexGrow(0);
        table.setItems(com.vaadin.flow.data.provider.DataProvider.ofCollection(rows));
        if (current != null) {
            name.setValue(current.name());
            for (RecipientListService.Member m : current.members()) {
                Row r = new Row();
                r.name = m.name() == null ? "" : m.name();
                r.email = m.email();
                r.attrs = attrText(m.attributes());
                r.optedOut = Boolean.TRUE.equals(m.optedOut());
                rows.add(r);
            }
            table.getDataProvider().refreshAll();
        }

        TextArea csv = new TextArea("Paste CSV");
        csv.setHelperText("Header row: name,email and any further columns (company, role, segment, ...). Duplicates by email are dropped.");
        csv.setWidthFull();
        csv.setMinHeight("8em");
        csv.setPlaceholder("name,email,company,segment\nAda Lovelace,ada@example.com,Analytical,beta");
        com.vaadin.flow.component.upload.Upload upload = new com.vaadin.flow.component.upload.Upload();
        com.vaadin.flow.component.upload.receivers.MemoryBuffer buffer = new com.vaadin.flow.component.upload.receivers.MemoryBuffer();
        upload.setReceiver(buffer);
        upload.setAcceptedFileTypes(".csv", "text/csv", "text/plain");
        upload.setMaxFiles(1);
        upload.setMaxFileSize(2_000_000);
        upload.addSucceededListener(e -> {
            try {
                csv.setValue(new String(buffer.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            } catch (java.io.IOException ex) {
                Notification.show("Could not read the file");
            }
        });
        Paragraph preview = new Paragraph();
        Button load = new Button("Preview and load into the table", e -> {
            try {
                var r = com.example.questionnaire.lists.CsvRecipientParser.parse(csv.getValue());
                for (RecipientListService.Member m : r.members()) {
                    Row row = new Row();
                    row.name = m.name() == null ? "" : m.name();
                    row.email = m.email();
                    row.attrs = attrText(m.attributes());
                    rows.add(row);
                }
                table.getDataProvider().refreshAll();
                preview.setText(r.members().size() + " rows loaded, " + r.duplicates() + " duplicates dropped"
                        + (r.errors().isEmpty() ? "." : "; skipped: " + r.errors().stream().limit(5)
                        .map(x -> "line " + x.line() + " (" + x.message() + ")").collect(java.util.stream.Collectors.joining(", "))
                        + (r.errors().size() > 5 ? " and " + (r.errors().size() - 5) + " more" : "")));
            } catch (ResponseStatusException ex) {
                preview.setText(ex.getReason());
            }
        });
        Button addRow = new Button("Add row", VaadinIcon.PLUS.create(), e -> {
            rows.add(new Row());
            table.getDataProvider().refreshAll();
        });

        Paragraph error = new Paragraph();
        error.getStyle().set("color", "var(--lumo-error-text-color)");
        VerticalLayout body = new VerticalLayout(name, csv, upload, load, preview, table, addRow, error);
        body.setPadding(false);
        d.add(body);

        Button save = new Button("Save", e -> {
            try {
                java.util.List<RecipientListService.Member> members = new java.util.ArrayList<>();
                for (Row r : rows) {
                    if (r.email.isBlank() && r.name.isBlank() && r.attrs.isBlank()) continue;
                    members.add(new RecipientListService.Member(r.email, r.name.isBlank() ? null : r.name, attrMap(r.attrs)));
                }
                if (current == null) {
                    lists.create(name.getValue(), members, user);
                } else {
                    lists.update(current.id(), name.getValue(), members, user);
                }
                d.close();
                refresh();
            } catch (ResponseStatusException ex) {
                error.setText(ex.getReason());
            }
        });
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        d.getFooter().add(new Button("Cancel", e -> d.close()), save);
        d.open();
    }

    private static TextField field(String value, java.util.function.Consumer<String> set) {
        TextField f = new TextField();
        f.setValue(value);
        f.setWidthFull();
        f.addValueChangeListener(e -> set.accept(e.getValue()));
        return f;
    }
}
