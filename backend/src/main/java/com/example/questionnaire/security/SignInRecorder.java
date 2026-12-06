package com.example.questionnaire.security;

import com.example.questionnaire.model.UserProfile;
import com.example.questionnaire.repository.UserProfileRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.event.AbstractAuthenticationFailureEvent;
import org.springframework.security.authentication.event.InteractiveAuthenticationSuccessEvent;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Every interactive sign-in (OIDC or local) creates the user's profile on first sight and
 * refreshes it afterwards, and logs one line. The event fires after the role check, so a refused
 * identity gets no profile. A local failure is logged here too.
 */
@Component
public class SignInRecorder {

    private static final Logger log = LoggerFactory.getLogger(SignInRecorder.class);

    private final UserProfileRepository profiles;

    public SignInRecorder(UserProfileRepository profiles) {
        this.profiles = profiles;
    }

    @EventListener
    public void onSuccess(InteractiveAuthenticationSuccessEvent event) {
        Authentication auth = event.getAuthentication();
        String sub;
        String username;
        String email = null;
        String method;
        if (auth.getPrincipal() instanceof OidcUser oidc) {
            sub = oidc.getSubject();
            username = oidc.getPreferredUsername();
            email = oidc.getEmail();
            method = "oidc";
        } else if (auth.getPrincipal() instanceof LocalUser local) {
            sub = local.sub();
            username = local.getUsername();
            method = "local";
        } else {
            return;
        }
        SignInLog.ok(sub, username, method);
        try {
            record(sub, username, email);
        } catch (RuntimeException e) {
            // A profile write must not lock anyone out.
            log.error("could not record the profile for sub={}: {}", SignInLog.clean(sub), e.toString());
        }
    }

    @EventListener
    public void onFailure(AbstractAuthenticationFailureEvent event) {
        if (event.getAuthentication() instanceof UsernamePasswordAuthenticationToken) {
            AuthenticationException ex = event.getException();
            String reason = ex instanceof DisabledException ? "disabled"
                    : ex instanceof LockedException ? "locked"
                    : ex instanceof BadCredentialsException || ex instanceof UsernameNotFoundException ? "bad_credentials"
                    : "error";
            SignInLog.failed("local", event.getAuthentication().getName(), reason);
        }
    }

    public void record(String sub, String username, String email) {
        UserProfile p = profiles.findById(sub).orElseGet(() -> new UserProfile(sub));
        p.setPreferredUsername(username);
        p.setEmail(email);
        p.setLastLoginAt(Instant.now());
        profiles.save(p);
    }
}
