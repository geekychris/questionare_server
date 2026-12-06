package com.example.questionnaire.security;

import com.example.questionnaire.model.LocalAccount;
import com.example.questionnaire.repository.LocalAccountRepository;
import org.springframework.context.annotation.Conditional;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Local accounts: one per person, each with its own BCrypt-hashed password.
 * Invalid input throws {@link IllegalArgumentException}; removing the last way in throws {@link IllegalStateException}.
 */
@Service
@Conditional(AuthModes.LocalOn.class)
public class LocalAccountService {

    public static final int MIN_PASSWORD_LENGTH = 12;
    private static final int MAX_PASSWORD_LENGTH = 72; // BCrypt ignores anything past 72 bytes
    private static final Pattern USERNAME = Pattern.compile("[a-z0-9][a-z0-9._@-]{0,63}");

    private final LocalAccountRepository accounts;
    private final PasswordEncoder encoder;

    public LocalAccountService(LocalAccountRepository accounts, PasswordEncoder encoder) {
        this.accounts = accounts;
        this.encoder = encoder;
    }

    @Transactional(readOnly = true)
    public List<LocalAccount> list() {
        return accounts.findAll().stream().sorted(java.util.Comparator.comparing(LocalAccount::getUsername)).toList();
    }

    @Transactional
    public LocalAccount create(String username, String password, List<String> roles) {
        String name = normalize(username);
        checkPassword(name, password);
        List<String> checked = checkRoles(roles);
        if (accounts.findByUsername(name).isPresent()) {
            throw new IllegalArgumentException("username already exists");
        }
        return accounts.save(new LocalAccount(name, encoder.encode(password), checked));
    }

    @Transactional
    public LocalAccount update(String id, List<String> roles, Boolean enabled) {
        LocalAccount a = get(id);
        boolean wasAdmin = a.isEnabled() && a.roleList().contains(RoleMapper.ADMIN);
        List<String> newRoles = roles != null ? checkRoles(roles) : a.roleList();
        boolean newEnabled = enabled != null ? enabled : a.isEnabled();
        boolean stillAdmin = newEnabled && newRoles.contains(RoleMapper.ADMIN);
        if (wasAdmin && !stillAdmin && otherEnabledAdmins(a) == 0) {
            throw new IllegalStateException("cannot disable or demote the last enabled admin");
        }
        a.setRoleList(newRoles);
        a.setEnabled(newEnabled);
        return accounts.save(a);
    }

    /** Admin reset: no current password needed. */
    @Transactional
    public void resetPassword(String id, String newPassword) {
        LocalAccount a = get(id);
        checkPassword(a.getUsername(), newPassword);
        a.setPasswordHash(encoder.encode(newPassword));
        accounts.save(a);
    }

    @Transactional
    public void changePassword(String id, String currentPassword, String newPassword) {
        LocalAccount a = get(id);
        if (currentPassword == null || !encoder.matches(currentPassword, a.getPasswordHash())) {
            throw new IllegalArgumentException("current password is wrong");
        }
        checkPassword(a.getUsername(), newPassword);
        a.setPasswordHash(encoder.encode(newPassword));
        accounts.save(a);
    }

    private LocalAccount get(String id) {
        return accounts.findById(id).orElseThrow(() -> new java.util.NoSuchElementException("no such account"));
    }

    private long otherEnabledAdmins(LocalAccount except) {
        return accounts.findAll().stream()
                .filter(x -> !x.getId().equals(except.getId()) && x.isEnabled() && x.roleList().contains(RoleMapper.ADMIN))
                .count();
    }

    static String normalize(String username) {
        String n = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        if (!USERNAME.matcher(n).matches()) {
            throw new IllegalArgumentException("username must be 1-64 characters: letters, digits, . _ @ -");
        }
        return n;
    }

    static void checkPassword(String username, String password) {
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("password must be at least " + MIN_PASSWORD_LENGTH + " characters");
        }
        if (password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("password must be at most " + MAX_PASSWORD_LENGTH + " bytes");
        }
        if (password.trim().equalsIgnoreCase(username)) {
            throw new IllegalArgumentException("password must not be the username");
        }
    }

    private static List<String> checkRoles(List<String> roles) {
        if (roles == null || roles.isEmpty()) {
            throw new IllegalArgumentException("at least one role is required");
        }
        List<String> out = roles.stream().map(r -> r == null ? "" : r.trim().toUpperCase(Locale.ROOT)).distinct().toList();
        for (String r : out) {
            if (!RoleMapper.KNOWN.contains(r)) {
                throw new IllegalArgumentException("unknown role '" + r + "' (admin, creator, respondent)");
            }
        }
        return out;
    }
}
