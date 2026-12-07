package com.example.questionnaire.service;

import com.example.questionnaire.lists.RecipientListService;
import com.example.questionnaire.lists.SuppressionService;
import com.example.questionnaire.mail.MailException;
import com.example.questionnaire.mail.MailService;
import com.example.questionnaire.mail.MessageTemplates;
import com.example.questionnaire.model.Campaign;
import com.example.questionnaire.model.CampaignRecipient;
import com.example.questionnaire.model.MailDelivery;
import com.example.questionnaire.model.RecipientToken;
import com.example.questionnaire.repository.CampaignRecipientRepository;
import com.example.questionnaire.repository.MailDeliveryRepository;
import com.example.questionnaire.repository.RecipientTokenRepository;
import com.example.questionnaire.security.CurrentUser;
import com.example.questionnaire.security.RecipientTokens;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A campaign's people: the snapshot of its recipient lists, personal-link tokens, the send queue
 * and the tracking numbers. Everything here is owner-or-admin only (a campaign the caller may not
 * manage is a 404). Raw tokens are returned to the caller exactly once (the link file) or placed in
 * an email by the delivery worker; only their hashes are stored.
 */
@Service
public class CampaignRecipientService {

    private static final Logger log = LoggerFactory.getLogger(CampaignRecipientService.class);

    private final CampaignService campaigns;
    private final RecipientListService lists;
    private final SuppressionService suppressions;
    private final CampaignRecipientRepository recipients;
    private final RecipientTokenRepository tokens;
    private final MailDeliveryRepository deliveries;
    private final MailService mail;
    private final ObjectMapper json;
    private final String publicUrl;

    public CampaignRecipientService(CampaignService campaigns, RecipientListService lists, SuppressionService suppressions,
                                    CampaignRecipientRepository recipients, RecipientTokenRepository tokens,
                                    MailDeliveryRepository deliveries, MailService mail, ObjectMapper json,
                                    @Value("${app.public-url:}") String publicUrl) {
        this.campaigns = campaigns;
        this.lists = lists;
        this.suppressions = suppressions;
        this.recipients = recipients;
        this.tokens = tokens;
        this.deliveries = deliveries;
        this.mail = mail;
        this.json = json;
        this.publicUrl = publicUrl == null ? "" : publicUrl.trim().replaceAll("/+$", "");
    }

    public record SyncResult(int added, int optedOut, int total) { }

    public record Tracking(long total, long invited, long started, long responded, long optedOut, long failed, double rate) { }

    /** A recipient as the owner sees it (PII). */
    public record RecipientView(Long id, String email, String name, Map<String, String> attributes, String status,
                                LocalDateTime invitedAt, int reminderCount, LocalDateTime respondedAt) { }

    public record DeliveryView(Long id, Long recipientId, String kind, String to, String status, int attempts,
                               String error, LocalDateTime createdAt, LocalDateTime sentAt, LocalDateTime nextAttemptAt) { }

    /** Adds the members of the given lists that are not yet recipients; never removes anyone (answers stay linked). */
    @Transactional
    public SyncResult sync(Long campaignId, List<Long> listIds, CurrentUser user) {
        Campaign c = campaigns.load(campaignId, user);
        if (listIds == null || listIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "listIds is required");
        }
        int added = 0;
        int out = 0;
        for (Long listId : listIds) {
            RecipientListService.Detail d = lists.get(listId, user); // 404 for lists the caller can't see
            for (RecipientListService.Member m : d.members()) {
                String email = SuppressionService.key(m.email());
                if (recipients.findByCampaignIdAndEmail(c.getId(), email).isPresent()) continue;
                CampaignRecipient r = new CampaignRecipient();
                r.setCampaignId(c.getId());
                r.setEmail(email);
                r.setName(m.name());
                r.setAttributes(m.attributes() == null || m.attributes().isEmpty() ? null : write(m.attributes()));
                boolean suppressed = Boolean.TRUE.equals(m.optedOut()) || suppressions.isSuppressed(email);
                r.setStatus(suppressed ? CampaignRecipient.Status.OPTED_OUT : CampaignRecipient.Status.PENDING);
                recipients.save(r);
                added++;
                if (suppressed) out++;
            }
        }
        return new SyncResult(added, out, (int) recipients.countByCampaignId(c.getId()));
    }

    @Transactional(readOnly = true)
    public List<RecipientView> list(Long campaignId, String status, int page, int size, CurrentUser user) {
        Campaign c = campaigns.load(campaignId, user);
        PageRequest pr = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 500));
        List<CampaignRecipient> rows;
        if (status == null || status.isBlank()) {
            rows = recipients.findByCampaignIdOrderById(c.getId(), pr);
        } else {
            CampaignRecipient.Status s;
            try {
                s = CampaignRecipient.Status.valueOf(status.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown status");
            }
            rows = recipients.findByCampaignIdAndStatusOrderById(c.getId(), s, pr);
        }
        return rows.stream().map(r -> new RecipientView(r.getId(), r.getEmail(), r.getName(),
                RecipientListService.readAttrs(r.getAttributes()), r.getStatus().name(), r.getInvitedAt(),
                r.getReminderCount(), r.getRespondedAt())).toList();
    }

    @Transactional(readOnly = true)
    public Tracking tracking(Long campaignId, CurrentUser user) {
        Campaign c = campaigns.load(campaignId, user);
        Long id = c.getId();
        long total = recipients.countByCampaignId(id);
        long responded = recipients.countByCampaignIdAndStatus(id, CampaignRecipient.Status.RESPONDED);
        long started = recipients.countByCampaignIdAndStatus(id, CampaignRecipient.Status.STARTED);
        long invited = recipients.countByCampaignIdAndStatus(id, CampaignRecipient.Status.INVITED) + started + responded;
        long optedOut = recipients.countByCampaignIdAndStatus(id, CampaignRecipient.Status.OPTED_OUT);
        long failed = deliveries.countByCampaignIdAndStatus(id, MailDelivery.Status.FAILED)
                + recipients.countByCampaignIdAndStatus(id, CampaignRecipient.Status.BOUNCED);
        long denominator = Math.max(invited, 0);
        double rate = denominator == 0 ? 0 : Math.round(1000.0 * responded / denominator) / 1000.0;
        return new Tracking(total, invited, started, responded, optedOut, failed, rate);
    }

    @Transactional(readOnly = true)
    public List<DeliveryView> deliveries(Long campaignId, int limit, CurrentUser user) {
        Campaign c = campaigns.load(campaignId, user);
        return deliveries.findByCampaignIdOrderByIdDesc(c.getId(), PageRequest.of(0, Math.min(Math.max(limit, 1), 500)))
                .stream().map(d -> new DeliveryView(d.getId(), d.getRecipientId(), d.getKind().name(), d.getToEmail(),
                        d.getStatus().name(), d.getAttempts(), d.getLastError(), d.getCreatedAt(), d.getSentAt(),
                        d.getNextAttemptAt())).toList();
    }

    /** Queues invite or reminder emails; returns how many were queued and how many skipped as opted out. */
    @Transactional
    public Map<String, Integer> send(Long campaignId, MailDelivery.Kind kind, boolean onlyNew, String origin, CurrentUser user) {
        Campaign c = campaigns.load(campaignId, user);
        String reason = mail.unavailableReason();
        if (reason != null) {
            throw new MailException(MailException.Kind.NOT_CONFIGURED, "email isn't configured: " + reason);
        }
        LocalDateTime now = LocalDateTime.now();
        if (!c.isAcceptingResponses(now)) {
            throw new MailException(MailException.Kind.INVALID, "this campaign isn't open (closed, not started or inactive)");
        }
        String base = baseUrl(origin);
        Set<CampaignRecipient.Status> eligible = kind == MailDelivery.Kind.INVITE
                ? (onlyNew ? EnumSet.of(CampaignRecipient.Status.PENDING)
                           : EnumSet.of(CampaignRecipient.Status.PENDING, CampaignRecipient.Status.INVITED, CampaignRecipient.Status.STARTED))
                : EnumSet.of(CampaignRecipient.Status.INVITED, CampaignRecipient.Status.STARTED);
        int queued = 0;
        int skipped = 0;
        for (CampaignRecipient r : recipients.findByCampaignIdAndStatusInOrderById(c.getId(), eligible)) {
            if (suppressions.isSuppressed(r.getEmail())) {
                r.setStatus(CampaignRecipient.Status.OPTED_OUT);
                recipients.save(r);
                skipped++;
                continue;
            }
            if (deliveries.existsByRecipientIdAndKindAndStatusIn(r.getId(), kind,
                    List.of(MailDelivery.Status.QUEUED, MailDelivery.Status.SENDING))) {
                continue; // already waiting in the queue
            }
            enqueue(c.getId(), r, kind, base, now);
            queued++;
        }
        log.info("campaign {} {}: {} queued, {} opted out ({})", c.getId(), kind, queued, skipped, user.name());
        return Map.of("queued", queued, "optedOut", skipped);
    }

    /** Queues one delivery row (used by the reminder scheduler too). */
    public void enqueue(Long campaignId, CampaignRecipient r, MailDelivery.Kind kind, String base, LocalDateTime now) {
        MailDelivery d = new MailDelivery();
        d.setCampaignId(campaignId);
        d.setRecipientId(r.getId());
        d.setKind(kind);
        d.setToEmail(r.getEmail());
        d.setStatus(MailDelivery.Status.QUEUED);
        d.setNextAttemptAt(now);
        d.setCreatedAt(now);
        d.setBaseUrl(base);
        deliveries.save(d);
    }

    /**
     * Fresh personal links as CSV ({@code name,email,link}) for authors who send from their own mailer.
     * Opted-out recipients and people who already answered are left out. Each call mints new tokens; the
     * earlier ones keep working. Marks pending recipients as invited.
     */
    @Transactional
    public String links(Long campaignId, String origin, CurrentUser user) {
        Campaign c = campaigns.load(campaignId, user);
        if (!c.isAcceptingResponses(LocalDateTime.now())) {
            throw new MailException(MailException.Kind.INVALID, "this campaign isn't open (closed, not started or inactive)");
        }
        String base = baseUrl(origin);
        StringBuilder b = new StringBuilder("name,email,link\r\n");
        int n = 0;
        for (CampaignRecipient r : recipients.findByCampaignIdOrderById(c.getId())) {
            if (r.getStatus() == CampaignRecipient.Status.OPTED_OUT || r.getStatus() == CampaignRecipient.Status.BOUNCED
                    || r.getStatus() == CampaignRecipient.Status.RESPONDED || suppressions.isSuppressed(r.getEmail())) {
                continue;
            }
            String token = issue(r.getId(), RecipientToken.Purpose.SURVEY);
            if (r.getStatus() == CampaignRecipient.Status.PENDING) {
                r.setStatus(CampaignRecipient.Status.INVITED);
                r.setInvitedAt(LocalDateTime.now());
                recipients.save(r);
            }
            b.append(com.example.questionnaire.export.ExportService.joinCsv(
                    List.of(r.getName() == null ? "" : r.getName(), r.getEmail(), personalLink(base, token)))).append("\r\n");
            n++;
        }
        // Audit line: who and how many, never the links.
        log.info("campaign {} personal links downloaded by {}: {} links", c.getId(), user.name(), n);
        return b.toString();
    }

    /** Stores a new token's hash for the recipient and returns the raw token. */
    @Transactional
    public String issue(Long recipientId, RecipientToken.Purpose purpose) {
        String raw = RecipientTokens.generate();
        tokens.save(new RecipientToken(recipientId, RecipientTokens.hash(raw), purpose));
        return raw;
    }

    public static String personalLink(String base, String token) {
        return base + "/r/k/" + token;
    }

    public static String unsubscribeLink(String base, String token) {
        return base + "/r/u/" + token;
    }

    /** The absolute base (no trailing slash) for links: app.public-url, else the request's origin. */
    public String baseUrl(String origin) {
        String b = !publicUrl.isEmpty() ? publicUrl : (origin == null ? "" : origin.replaceAll("/+$", ""));
        if (!b.startsWith("http")) {
            throw new MailException(MailException.Kind.NOT_CONFIGURED, "the survey's public address isn't known (set APP_PUBLIC_URL)");
        }
        return b;
    }

    /** Placeholder values for one recipient. */
    public static Map<String, String> values(Campaign c, CampaignRecipient r, String link, String unsubscribeLink) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("name", r.getName() == null || r.getName().isBlank() ? "there" : MessageTemplates.capped(r.getName()));
        v.put("survey", MessageTemplates.capped(c.getName()));
        v.put("link", link);
        v.put("unsubscribe_link", unsubscribeLink);
        v.put("close_date", c.getEndDate() == null ? "no closing date set"
                : java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy, HH:mm", Locale.ENGLISH).format(c.getEndDate()));
        return v;
    }

    private String write(Object o) {
        try {
            return json.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
