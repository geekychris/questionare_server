package com.example.questionnaire.warehouse;

import com.example.questionnaire.labelhive.ResponseLabel;
import com.example.questionnaire.labelhive.ResponseLabelRepository;
import com.example.questionnaire.model.Campaign;
import com.example.questionnaire.repository.CampaignRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes labels pulled from LabelHive to the warehouse's {@code response_labels} table, through
 * {@link LakeWriter#upsert} (a MERGE by key, so repeating it changes nothing). It runs inside the warehouse pass, so
 * with no warehouse configured the rows simply stay unsynced ({@code warehouse_synced_at} null).
 * The join to responses is on {@code response_id}: the same submission id the response events carry.
 */
@Component
public class LabelSink {

    static final int BATCH = 200;

    private final ResponseLabelRepository labels;
    private final CampaignRepository campaigns;
    private final TransactionTemplate tx;

    public LabelSink(ResponseLabelRepository labels, CampaignRepository campaigns, PlatformTransactionManager txm) {
        this.labels = labels;
        this.campaigns = campaigns;
        this.tx = new TransactionTemplate(txm);
    }

    /** Writes every label not yet in the warehouse; returns how many rows were written. */
    public int sync(LakeWriter lake) {
        int written = 0;
        while (true) {
            List<ResponseLabel> batch = labels.findByWarehouseSyncedAtIsNullOrderByIdAsc(PageRequest.of(0, BATCH));
            if (batch.isEmpty()) {
                return written;
            }
            lake.upsert(WarehouseTables.RESPONSE_LABELS, rows(batch));
            LocalDateTime now = LocalDateTime.now();
            tx.executeWithoutResult(st -> {
                batch.forEach(l -> l.setWarehouseSyncedAt(now));
                labels.saveAll(batch);
            });
            written += batch.size();
        }
    }

    List<Map<String, Object>> rows(List<ResponseLabel> batch) {
        Map<Long, Long> surveyOf = new HashMap<>();
        List<Map<String, Object>> out = new ArrayList<>();
        for (ResponseLabel l : batch) {
            Long survey = surveyOf.computeIfAbsent(l.getCampaignId(), id -> tx.execute(st -> campaigns.findById(id)
                    .map(Campaign::getSurveyVersion).map(v -> v.getSurvey().getId()).orElse(null)));
            out.add(row(l, survey));
        }
        return out;
    }

    static Map<String, Object> row(ResponseLabel l, Long surveyId) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("response_id", l.getSubmissionId());
        r.put("question", l.getQuestion());
        r.put("labeling_run_id", l.getRunId());
        r.put("campaign_id", l.getCampaignId());
        r.put("survey_id", surveyId);
        r.put("template_type", l.getTemplateType());
        r.put("label", l.getLabelText());
        r.put("label_json", l.getLabelJson());
        r.put("agreement", l.getAgreement());
        r.put("n_judgments", l.getJudgments());
        r.put("is_gold", l.isGold());
        r.put("gold_correct", l.getGoldCorrect());
        r.put("status", l.getStatus().name());
        r.put("labeled_at", DimensionSync.odt(l.getLabeledAt()));
        return DimensionSync.hashed(r);
    }
}
