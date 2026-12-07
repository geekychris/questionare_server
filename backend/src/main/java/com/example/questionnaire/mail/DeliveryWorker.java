package com.example.questionnaire.mail;

import com.example.questionnaire.model.Campaign;
import com.example.questionnaire.model.CampaignRecipient;
import com.example.questionnaire.model.MailDelivery;
import com.example.questionnaire.model.RecipientToken;
import com.example.questionnaire.lists.SuppressionService;
import com.example.questionnaire.repository.CampaignRecipientRepository;
import com.example.questionnaire.repository.CampaignRepository;
import com.example.questionnaire.repository.MailDeliveryRepository;
import com.example.questionnaire.service.CampaignRecipientService;
import com.example.questionnaire.service.CampaignService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Drains the mail outbox ({@code mail_deliveries}): picks due QUEUED rows, re-checks that the
 * campaign is still open and the address not opted out, mints a fresh personal link, and sends
 * through {@link MailService}. At most {@code app.mail.throttle-per-minute} messages a minute (on
 * top of MailService's hourly limits). Transient failures retry after 1, 5 and 30 minutes, then the
 * row is FAILED (4 attempts). An invalid address, or a permanent SMTP rejection (5xx), fails once.
 * A rate-limit answer from MailService re-queues the row without spending an attempt.
 * The delivery log holds status and a sanitised error, never a link. Assumes one replica.
 */
@Component
public class DeliveryWorker {

    private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);

    static final Duration[] BACKOFF = {Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(30)};
    static final int MAX_ATTEMPTS = 4;
    private static final Pattern PERMANENT = Pattern.compile("\\b55[0-4]\\b");

    private final MailDeliveryRepository deliveries;
    private final CampaignRepository campaigns;
    private final CampaignRecipientRepository recipients;
    private final CampaignRecipientService recipientService;
    private final CampaignService campaignService;
    private final SuppressionService suppressions;
    private final MailService mail;
    private final boolean enabled;
    private final int throttlePerMinute;
    private final Deque<Instant> sentTimes = new ArrayDeque<>();

    public DeliveryWorker(MailDeliveryRepository deliveries, CampaignRepository campaigns,
                          CampaignRecipientRepository recipients, CampaignRecipientService recipientService,
                          CampaignService campaignService, SuppressionService suppressions, MailService mail,
                          @Value("${app.mail.worker-enabled:true}") boolean enabled,
                          @Value("${app.mail.throttle-per-minute:30}") int throttlePerMinute) {
        this.deliveries = deliveries;
        this.campaigns = campaigns;
        this.recipients = recipients;
        this.recipientService = recipientService;
        this.campaignService = campaignService;
        this.suppressions = suppressions;
        this.mail = mail;
        this.enabled = enabled;
        this.throttlePerMinute = throttlePerMinute;
    }

    @Scheduled(fixedDelayString = "${app.mail.worker-poll-millis:5000}", initialDelay = 5000)
    public void run() {
        if (enabled) {
            tick(Clock.systemDefaultZone());
        }
    }

    /** One pass at the clock's time; returns how many rows were handled. Public for tests. */
    public synchronized int tick(Clock clock) {
        LocalDateTime now = LocalDateTime.now(clock);
        // A row left SENDING by a crash goes back in the queue after ten minutes.
        for (MailDelivery stuck : deliveries.findByStatusAndNextAttemptAtBefore(MailDelivery.Status.SENDING, now.minusMinutes(10))) {
            stuck.setStatus(MailDelivery.Status.QUEUED);
            deliveries.save(stuck);
        }
        int handled = 0;
        for (MailDelivery d : deliveries.findDue(now, PageRequest.of(0, 100))) {
            if (!roomInMinute(clock)) {
                break;
            }
            process(d, clock);
            handled++;
        }
        return handled;
    }

    /** Forgets the sends counted against the per-minute throttle (a hook for tests that share one worker). */
    public synchronized void resetThrottle() {
        sentTimes.clear();
    }

    private boolean roomInMinute(Clock clock) {
        if (throttlePerMinute <= 0) return true;
        Instant cutoff = clock.instant().minusSeconds(60);
        while (!sentTimes.isEmpty() && sentTimes.peekFirst().isBefore(cutoff)) {
            sentTimes.pollFirst();
        }
        return sentTimes.size() < throttlePerMinute;
    }

    private void process(MailDelivery d, Clock clock) {
        LocalDateTime now = LocalDateTime.now(clock);
        Optional<Campaign> campaign = campaigns.findById(d.getCampaignId());
        Optional<CampaignRecipient> recipient = recipients.findById(d.getRecipientId());
        if (campaign.isEmpty() || recipient.isEmpty()) {
            finish(d, MailDelivery.Status.SKIPPED, "campaign or recipient no longer exists", now);
            return;
        }
        Campaign c = campaign.get();
        CampaignRecipient r = recipient.get();
        if (!c.isAcceptingResponses(now)) {
            finish(d, MailDelivery.Status.SKIPPED, "campaign closed", now);
            return;
        }
        if (suppressions.isSuppressed(d.getToEmail()) || r.getStatus() == CampaignRecipient.Status.OPTED_OUT) {
            finish(d, MailDelivery.Status.SKIPPED_OPTOUT, "address opted out", now);
            return;
        }
        if (d.getKind() == MailDelivery.Kind.REMINDER && r.getStatus() == CampaignRecipient.Status.RESPONDED) {
            finish(d, MailDelivery.Status.SKIPPED, "already responded", now);
            return;
        }
        d.setStatus(MailDelivery.Status.SENDING);
        d.setNextAttemptAt(now);
        deliveries.save(d);
        try {
            sendOne(d, c, r);
        } catch (MailException e) {
            handleFailure(d, r, e, now);
            return;
        } catch (RuntimeException e) {
            handleFailure(d, r, new MailException(MailException.Kind.FAILED, e.getClass().getSimpleName()), now);
            return;
        }
        sentTimes.addLast(clock.instant());
        d.setAttempts(d.getAttempts() + 1);
        d.setStatus(MailDelivery.Status.SENT);
        d.setSentAt(now);
        d.setLastError(null);
        deliveries.save(d);
        markSent(d, r, now);
        campaignService.recordInvites(c.getId(), 1);
    }

    private void sendOne(MailDelivery d, Campaign c, CampaignRecipient r) {
        boolean reminder = d.getKind() == MailDelivery.Kind.REMINDER;
        String base = d.getBaseUrl();
        if (base == null || !base.startsWith("http")) {
            throw new MailException(MailException.Kind.NOT_CONFIGURED, "no public address for the links");
        }
        String subjectT = reminder ? or(c.getReminderSubject(), MessageTemplates.DEFAULT_REMINDER_SUBJECT)
                : or(c.getInviteSubject(), MessageTemplates.DEFAULT_INVITE_SUBJECT);
        String bodyT = reminder ? or(c.getReminderBody(), MessageTemplates.DEFAULT_REMINDER_BODY)
                : or(c.getInviteBody(), MessageTemplates.DEFAULT_INVITE_BODY);
        // Fresh tokens for this message; the raw values live only in this method.
        String link = CampaignRecipientService.personalLink(base, recipientService.issue(r.getId(), RecipientToken.Purpose.SURVEY));
        String unsub = CampaignRecipientService.unsubscribeLink(base, recipientService.issue(r.getId(), RecipientToken.Purpose.UNSUB));
        Map<String, String> values = CampaignRecipientService.values(c, r, link, unsub);
        String subject = MessageTemplates.subjectLine(MessageTemplates.render(subjectT, values));
        String body = MessageTemplates.render(MessageTemplates.withUnsubscribe(bodyT), values);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("List-Unsubscribe", "<" + unsub + ">");
        headers.put("List-Unsubscribe-Post", "List-Unsubscribe=One-Click");
        mail.send(d.getToEmail(), subject, body, headers);
    }

    private void handleFailure(MailDelivery d, CampaignRecipient r, MailException e, LocalDateTime now) {
        String error = sanitise(e.getMessage());
        if (e.getKind() == MailException.Kind.RATE_LIMITED) {
            d.setStatus(MailDelivery.Status.QUEUED);
            d.setNextAttemptAt(now.plusMinutes(1));
            d.setLastError(error);
            deliveries.save(d);
            return;
        }
        d.setAttempts(d.getAttempts() + 1);
        d.setLastError(error);
        boolean permanent = e.getKind() == MailException.Kind.INVALID
                || (e.getKind() == MailException.Kind.FAILED && PERMANENT.matcher(String.valueOf(e.getMessage())).find());
        if (permanent) {
            d.setStatus(MailDelivery.Status.FAILED);
            deliveries.save(d);
            r.setStatus(CampaignRecipient.Status.BOUNCED);
            recipients.save(r);
            log.warn("delivery {} failed permanently", d.getId());
        } else if (d.getAttempts() >= MAX_ATTEMPTS) {
            d.setStatus(MailDelivery.Status.FAILED);
            deliveries.save(d);
            log.warn("delivery {} failed after {} attempts", d.getId(), d.getAttempts());
        } else {
            d.setStatus(MailDelivery.Status.QUEUED);
            d.setNextAttemptAt(now.plus(BACKOFF[d.getAttempts() - 1]));
            deliveries.save(d);
        }
    }

    private void markSent(MailDelivery d, CampaignRecipient r, LocalDateTime now) {
        recipients.findById(r.getId()).ifPresent(cur -> {
            if (d.getKind() == MailDelivery.Kind.INVITE) {
                if (cur.getStatus() == CampaignRecipient.Status.PENDING) {
                    cur.setStatus(CampaignRecipient.Status.INVITED);
                }
                if (cur.getInvitedAt() == null) cur.setInvitedAt(now);
            } else {
                cur.setLastReminderAt(now);
            }
            recipients.save(cur);
        });
    }

    private void finish(MailDelivery d, MailDelivery.Status status, String why, LocalDateTime now) {
        d.setStatus(status);
        d.setLastError(why);
        d.setNextAttemptAt(now);
        deliveries.save(d);
    }

    private static String or(String v, String dflt) {
        return v == null || v.isBlank() ? dflt : v;
    }

    /** One line, no control characters, at most 500 characters; mail errors never hold links, but be safe. */
    static String sanitise(String s) {
        String t = s == null ? "" : s.replaceAll("[\\p{Cntrl}]+", " ").replaceAll("\\s+", " ").trim();
        t = t.replaceAll("/r/[ku]/[A-Za-z0-9_-]{22}", "/r/…");
        return t.length() > 500 ? t.substring(0, 500) : t;
    }
}
