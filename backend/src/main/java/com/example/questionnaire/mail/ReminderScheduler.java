package com.example.questionnaire.mail;

import com.example.questionnaire.lists.SuppressionService;
import com.example.questionnaire.model.Campaign;
import com.example.questionnaire.model.CampaignRecipient;
import com.example.questionnaire.model.MailDelivery;
import com.example.questionnaire.repository.CampaignRecipientRepository;
import com.example.questionnaire.repository.CampaignRepository;
import com.example.questionnaire.repository.MailDeliveryRepository;
import com.example.questionnaire.service.CampaignRecipientService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;

/**
 * Hourly: for every open campaign with reminder days (e.g. "3,7"), queues a REMINDER for each
 * recipient who was invited, has not answered, is not opted out, and whose next reminder is due
 * (invited_at + days[reminder_count]). The count moves when the reminder is queued, so one offset
 * is never queued twice. The {@link DeliveryWorker} does the sending.
 */
@Component
public class ReminderScheduler {

    private static final Logger log = LoggerFactory.getLogger(ReminderScheduler.class);

    private final CampaignRepository campaigns;
    private final CampaignRecipientRepository recipients;
    private final MailDeliveryRepository deliveries;
    private final SuppressionService suppressions;
    private final CampaignRecipientService recipientService;
    private final boolean enabled;
    private final String publicUrl;

    public ReminderScheduler(CampaignRepository campaigns, CampaignRecipientRepository recipients,
                             MailDeliveryRepository deliveries, SuppressionService suppressions,
                             CampaignRecipientService recipientService,
                             @Value("${app.mail.worker-enabled:true}") boolean enabled,
                             @Value("${app.public-url:}") String publicUrl) {
        this.campaigns = campaigns;
        this.recipients = recipients;
        this.deliveries = deliveries;
        this.suppressions = suppressions;
        this.recipientService = recipientService;
        this.enabled = enabled;
        this.publicUrl = publicUrl == null ? "" : publicUrl.trim().replaceAll("/+$", "");
    }

    @Scheduled(cron = "${app.mail.reminder-cron:0 5 * * * *}")
    public void run() {
        if (enabled) {
            tick(Clock.systemDefaultZone());
        }
    }

    /** Queues the due reminders at the clock's time; returns how many. Public for tests. */
    public int tick(Clock clock) {
        LocalDateTime now = LocalDateTime.now(clock);
        int queued = 0;
        for (Campaign c : campaigns.findAll()) {
            List<Integer> days = c.reminderDayList();
            if (days.isEmpty() || !c.isAcceptingResponses(now)) continue;
            var open = EnumSet.of(CampaignRecipient.Status.INVITED, CampaignRecipient.Status.STARTED);
            for (CampaignRecipient r : recipients.findByCampaignIdAndStatusInOrderById(c.getId(), open)) {
                if (r.getInvitedAt() == null || r.getReminderCount() >= days.size()) continue;
                if (now.isBefore(r.getInvitedAt().plusDays(days.get(r.getReminderCount())))) continue;
                if (suppressions.isSuppressed(r.getEmail())) continue;
                String base = !publicUrl.isEmpty() ? publicUrl
                        : deliveries.findFirstByRecipientIdOrderByIdDesc(r.getId()).map(MailDelivery::getBaseUrl).orElse(null);
                if (base == null) continue; // links by file only and no public address: nothing to build a link on
                recipientService.enqueue(c.getId(), r, MailDelivery.Kind.REMINDER, base, now);
                r.setReminderCount(r.getReminderCount() + 1);
                r.setLastReminderAt(now);
                recipients.save(r);
                queued++;
            }
        }
        if (queued > 0) log.info("{} reminders queued", queued);
        return queued;
    }
}
