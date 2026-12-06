package com.example.questionnaire.security;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.StringUtils;

/**
 * Which sign-in methods are on:
 * <ul>
 *   <li>{@code OIDC_ISSUER} set: OIDC on; local accounts off unless {@code LOCAL_LOGIN_ENABLED=true}.</li>
 *   <li>{@code OIDC_ISSUER} empty: standalone, local accounts on ({@code LOCAL_LOGIN_ENABLED} is ignored).</li>
 * </ul>
 */
public final class AuthModes {

    private AuthModes() {
    }

    public static boolean oidc(OidcSettings settings) {
        return settings.enabled();
    }

    public static boolean local(OidcSettings settings, boolean localLoginFlag) {
        return !settings.enabled() || localLoginFlag;
    }

    private static boolean oidc(Environment env) {
        return StringUtils.hasText(env.getProperty("app.oidc.issuer"));
    }

    /** Matches when OIDC is configured. */
    public static class OidcOn implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return oidc(context.getEnvironment());
        }
    }

    /** Matches when local accounts are a sign-in method. */
    public static class LocalOn implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Environment env = context.getEnvironment();
            return !oidc(env) || env.getProperty("app.auth.local-login", Boolean.class, false);
        }
    }
}
