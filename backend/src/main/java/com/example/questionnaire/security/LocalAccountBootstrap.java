package com.example.questionnaire.security;

import com.example.questionnaire.repository.LocalAccountRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Conditional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;

/**
 * Creates the first admin when local sign-in is on and no account exists yet; it never runs again
 * once any account exists. The password comes from {@code LOCAL_ADMIN_PASSWORD_FILE} or
 * {@code LOCAL_ADMIN_PASSWORD}; with neither, a random one is generated and logged once. It
 * belongs to that one account only. Further users are created by an admin, each with their own.
 */
@Component
@Conditional(AuthModes.LocalOn.class)
public class LocalAccountBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(LocalAccountBootstrap.class);

    private final LocalAccountRepository accounts;
    private final LocalAccountService service;
    private final String username;
    private final String password;
    private final String passwordFile;

    public LocalAccountBootstrap(LocalAccountRepository accounts, LocalAccountService service,
                                 @Value("${app.local.admin-username:admin}") String username,
                                 @Value("${app.local.admin-password:}") String password,
                                 @Value("${app.local.admin-password-file:}") String passwordFile) {
        this.accounts = accounts;
        this.service = service;
        this.username = StringUtils.hasText(username) ? username : "admin";
        this.password = password;
        this.passwordFile = passwordFile;
    }

    @Override
    public void run(ApplicationArguments args) {
        bootstrap();
    }

    /** @return true when an account was created */
    public boolean bootstrap() {
        if (accounts.count() > 0) {
            return false;
        }
        String pw = configuredPassword();
        boolean generated = !StringUtils.hasText(pw);
        if (generated) {
            byte[] b = new byte[18];
            new SecureRandom().nextBytes(b);
            pw = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        }
        try {
            service.create(username, pw, List.of(RoleMapper.ADMIN));
        } catch (DataIntegrityViolationException e) {
            return false; // another instance created it first
        }
        if (generated) {
            log.warn("Created local admin '{}' with the one-time password {} (LOCAL_ADMIN_PASSWORD not set). "
                    + "Sign in and change it with POST /api/me/password.", username, pw);
        } else {
            log.info("Created local admin '{}'", username);
        }
        return true;
    }

    private String configuredPassword() {
        if (StringUtils.hasText(passwordFile)) {
            try {
                return Files.readString(Path.of(passwordFile.trim()), StandardCharsets.UTF_8).trim();
            } catch (IOException e) {
                throw new IllegalStateException("LOCAL_ADMIN_PASSWORD_FILE cannot be read: " + passwordFile, e);
            }
        }
        return password;
    }
}
