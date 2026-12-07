package com.example.questionnaire.warehouse;

import com.example.questionnaire.events.Pseudonymizer;
import com.example.questionnaire.lists.RecipientListService;
import com.example.questionnaire.model.Campaign;
import com.example.questionnaire.model.CampaignRecipient;
import com.example.questionnaire.model.Question;
import com.example.questionnaire.model.Survey;
import com.example.questionnaire.model.SurveyVersion;
import com.example.questionnaire.repository.CampaignRecipientRepository;
import com.example.questionnaire.repository.CampaignRepository;
import com.example.questionnaire.repository.SurveyRepository;
import com.example.questionnaire.warehouse.WarehouseTables.Table;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Snapshots the dimension tables (surveys, questions, campaigns, recipients) from the app database. Rows
 * carry a hash of their content: only rows that are new or whose hash differs are written. No email and
 * no name is ever read into a row: recipients are identified by a campaign-scoped pseudonym.
 */
@Component
public class DimensionSync {

    private final SurveyRepository surveys;
    private final CampaignRepository campaigns;
    private final CampaignRecipientRepository recipients;
    private final Pseudonymizer pseudonyms;
    private final TransactionTemplate readOnly;

    public DimensionSync(SurveyRepository surveys, CampaignRepository campaigns, CampaignRecipientRepository recipients,
                         Pseudonymizer pseudonyms, PlatformTransactionManager txm) {
        this.readOnly = new TransactionTemplate(txm);
        this.readOnly.setReadOnly(true);
        this.surveys = surveys;
        this.campaigns = campaigns;
        this.recipients = recipients;
        this.pseudonyms = pseudonyms;
    }

    /** Writes every changed dimension row; returns how many rows were written. */
    public int sync(LakeWriter lake) {
        int written = 0;
        for (Map.Entry<Table, List<Map<String, Object>>> e : snapshot().entrySet()) {
            Table t = e.getKey();
            Map<String, String> existing = lake.hashes(t);
            List<Map<String, Object>> changed = e.getValue().stream()
                    .filter(r -> !String.valueOf(r.get("row_hash")).equals(existing.get(key(t, r)))).toList();
            if (!changed.isEmpty()) {
                lake.upsert(t, changed);
                written += changed.size();
            }
        }
        return written;
    }

    static String key(Table t, Map<String, Object> row) {
        return t.key().stream().map(k -> String.valueOf(row.get(k))).collect(Collectors.joining("|"));
    }

    /** The current content of the four dimension tables, read in one transaction (entities load lazily). */
    public Map<Table, List<Map<String, Object>>> snapshot() {
        return readOnly.execute(status -> read());
    }

    private Map<Table, List<Map<String, Object>>> read() {
        LocalDateTime now = LocalDateTime.now();
        List<Map<String, Object>> surveyRows = new ArrayList<>();
        List<Map<String, Object>> questionRows = new ArrayList<>();
        for (Survey s : surveys.findAllByOrderByIdDesc()) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("survey_id", s.getId());
            r.put("survey_key", s.getKey());
            r.put("name", s.getTitle());
            r.put("description", s.getDescription());
            r.put("created_at", odt(s.getCreatedAt()));
            surveyRows.add(hashed(r));
            for (SurveyVersion v : s.getVersions()) {
                if (!v.isPublished()) {
                    continue;
                }
                for (Question q : v.questions()) {
                    Map<String, Object> qr = new LinkedHashMap<>();
                    qr.put("survey_id", s.getId());
                    qr.put("survey_version", v.getVersionNo());
                    qr.put("qid", q.getQid());
                    qr.put("machine_name", q.getMachineName());
                    qr.put("question_type", q.getType());
                    qr.put("text", q.getText());
                    qr.put("required", q.isRequired());
                    qr.put("order_index", q.getOrderIndex());
                    qr.put("option_codes", q.getOptions().stream().map(o -> o.getValueCode()).filter(java.util.Objects::nonNull)
                            .collect(Collectors.joining(",")));
                    questionRows.add(hashed(qr));
                }
            }
        }
        List<Map<String, Object>> campaignRows = new ArrayList<>();
        List<Map<String, Object>> recipientRows = new ArrayList<>();
        for (Campaign c : campaigns.findAllByOrderByIdDesc()) {
            SurveyVersion v = c.getSurveyVersion();
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("campaign_id", c.getId());
            r.put("survey_id", v.getSurvey().getId());
            r.put("survey_version", v.getVersionNo());
            r.put("name", c.getName());
            r.put("start_date", odt(c.getStartDate()));
            r.put("end_date", odt(c.getEndDate()));
            r.put("status", c.isAcceptingResponses(now) ? "open" : c.getStartDate() != null && now.isBefore(c.getStartDate()) && c.isActive() ? "scheduled" : "closed");
            r.put("require_login", c.isRequireLogin());
            r.put("allow_edit", c.isAllowEdit());
            r.put("carry_attributes", c.isCarryAttributes());
            r.put("created_at", odt(c.getCreatedAt()));
            campaignRows.add(hashed(r));
            for (CampaignRecipient rc : recipients.findByCampaignIdOrderById(c.getId())) {
                Map<String, Object> rr = new LinkedHashMap<>();
                rr.put("campaign_id", c.getId());
                rr.put("recipient_pseudonym", pseudonyms.recipient(c.getId(), rc.getId()));
                rr.put("status", rc.getStatus().name());
                rr.put("invited_at", odt(rc.getInvitedAt()));
                rr.put("responded_at", odt(rc.getRespondedAt()));
                rr.put("reminder_count", rc.getReminderCount());
                rr.put("attributes", c.isCarryAttributes() ? new TreeMap<>(RecipientListService.readAttrs(rc.getAttributes())) : Map.<String, String>of());
                recipientRows.add(hashed(rr));
            }
        }
        Map<Table, List<Map<String, Object>>> out = new LinkedHashMap<>();
        out.put(WarehouseTables.SURVEYS, surveyRows);
        out.put(WarehouseTables.QUESTIONS, questionRows);
        out.put(WarehouseTables.CAMPAIGNS, campaignRows);
        out.put(WarehouseTables.RECIPIENTS, recipientRows);
        return out;
    }

    static OffsetDateTime odt(LocalDateTime t) {
        return t == null ? null : t.atZone(ZoneId.systemDefault()).toOffsetDateTime();
    }

    /** Adds the row_hash: SHA-256 over the row's values in column order. */
    static Map<String, Object> hashed(Map<String, Object> row) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (Map.Entry<String, Object> e : row.entrySet()) {
                Object v = e.getValue();
                String s = v instanceof OffsetDateTime o ? String.valueOf(o.toInstant()) : String.valueOf(v);
                md.update((e.getKey() + "=" + s + "\u0001").getBytes(StandardCharsets.UTF_8));
            }
            row.put("row_hash", HexFormat.of().formatHex(md.digest()));
            return row;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
