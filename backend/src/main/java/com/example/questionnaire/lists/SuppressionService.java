package com.example.questionnaire.lists;

import com.example.questionnaire.model.CampaignRecipient;
import com.example.questionnaire.model.EmailSuppression;
import com.example.questionnaire.repository.CampaignRecipientRepository;
import com.example.questionnaire.repository.EmailSuppressionRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The opt-out list: one global set of lower-cased addresses, honoured by every send path
 * (campaign sync, the delivery worker, the legacy invite call) and for every list and owner.
 */
@Service
public class SuppressionService {

    private final EmailSuppressionRepository repo;
    private final CampaignRecipientRepository recipients;

    public SuppressionService(EmailSuppressionRepository repo, CampaignRecipientRepository recipients) {
        this.repo = repo;
        this.recipients = recipients;
    }

    public static String key(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    @Transactional(readOnly = true)
    public boolean isSuppressed(String email) {
        return repo.findByEmail(key(email)).isPresent();
    }

    /** The lower-cased addresses among {@code emails} that are suppressed. */
    @Transactional(readOnly = true)
    public Set<String> suppressedAmong(Collection<String> emails) {
        Set<String> keys = new HashSet<>();
        emails.forEach(e -> keys.add(key(e)));
        Set<String> out = new HashSet<>();
        if (keys.isEmpty()) return out;
        // chunked so a long list never exceeds a database's parameter limit
        List<String> all = List.copyOf(keys);
        for (int i = 0; i < all.size(); i += 500) {
            repo.findByEmailIn(all.subList(i, Math.min(all.size(), i + 500))).forEach(s -> out.add(s.getEmail()));
        }
        return out;
    }

    /** Idempotent; also marks the address's open recipients (not those who already answered) as opted out. */
    @Transactional
    public boolean add(String email, String reason, String source) {
        String k = key(email);
        if (k.isEmpty()) return false;
        boolean created = false;
        if (repo.findByEmail(k).isEmpty()) {
            try {
                repo.saveAndFlush(new EmailSuppression(k, reason, source));
                created = true;
            } catch (DataIntegrityViolationException e) {
                // a concurrent request recorded it first
            }
        }
        for (CampaignRecipient r : recipients.findByEmail(k)) {
            if (r.getStatus() != CampaignRecipient.Status.RESPONDED) {
                r.setStatus(CampaignRecipient.Status.OPTED_OUT);
                recipients.save(r);
            }
        }
        return created;
    }

    @Transactional
    public boolean remove(String email) {
        return repo.findByEmail(key(email)).map(s -> {
            repo.delete(s);
            return true;
        }).orElse(false);
    }

    @Transactional(readOnly = true)
    public List<EmailSuppression> all() {
        return repo.findAllByOrderByEmailAsc();
    }
}
