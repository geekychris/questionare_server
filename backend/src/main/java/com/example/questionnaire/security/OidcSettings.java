package com.example.questionnaire.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Settings for signing in against a standard OpenID Connect provider (authorization-code flow
 * with PKCE). Bound from {@code app.oidc.*}, which application.yml maps to the {@code OIDC_*}
 * environment variables. See README "Authentication". An empty issuer means standalone mode
 * (local accounts, no provider).
 *
 * @param issuer           OIDC_ISSUER, e.g. https://auth.example.com (browser-facing; also the expected {@code iss})
 * @param backchannelUrl   OIDC_BACKCHANNEL_URL, base for discovery, token and JWKS calls; defaults to the issuer
 * @param clientId         OIDC_CLIENT_ID
 * @param clientSecret     OIDC_CLIENT_SECRET (wins over the file when both are set)
 * @param clientSecretFile OIDC_CLIENT_SECRET_FILE, a file holding the secret (read once at startup)
 * @param scopes           OIDC_SCOPES, space or comma separated; must include {@code openid}; default "openid profile email"
 * @param rolesClaim       OIDC_ROLES_CLAIM, the claim carrying the user's roles; default "roles"
 * @param roleMap          OIDC_ROLE_MAP, {@code provider=app,provider2=app2}; empty = the claim already uses
 *                         the app's role names. Non-empty = only the mapped provider roles grant access.
 */
@ConfigurationProperties(prefix = "app.oidc")
public record OidcSettings(String issuer, String backchannelUrl, String clientId, String clientSecret,
                           String clientSecretFile, String scopes, String rolesClaim, String roleMap) {

    public static final String REGISTRATION_ID = "oidc";
    public static final String DEFAULT_SCOPES = "openid profile email";
    public static final String DEFAULT_ROLES_CLAIM = "roles";

    /** True when a provider is configured; false means standalone (local accounts only). */
    public boolean enabled() {
        return StringUtils.hasText(issuer);
    }

    public String issuerBase() {
        return trimSlash(issuer);
    }

    public String backchannelBase() {
        return StringUtils.hasText(backchannelUrl) ? trimSlash(backchannelUrl) : issuerBase();
    }

    public List<String> scopeList() {
        String raw = StringUtils.hasText(scopes) ? scopes : DEFAULT_SCOPES;
        List<String> out = new ArrayList<>();
        for (String s : raw.trim().split("[\\s,]+")) {
            if (!s.isEmpty() && !out.contains(s)) {
                out.add(s);
            }
        }
        return out;
    }

    public String rolesClaimName() {
        return StringUtils.hasText(rolesClaim) ? rolesClaim.trim() : DEFAULT_ROLES_CLAIM;
    }

    /** Provider role (lower-case) to app role (upper-case: ADMIN, CREATOR, RESPONDENT); empty when unset. */
    public Map<String, String> roleMapping() {
        Map<String, String> out = new LinkedHashMap<>();
        if (!StringUtils.hasText(roleMap)) {
            return out;
        }
        for (String pair : roleMap.split(",")) {
            if (pair.isBlank()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String from = eq < 0 ? "" : pair.substring(0, eq).trim();
            String to = eq < 0 ? "" : pair.substring(eq + 1).trim().toUpperCase(Locale.ROOT);
            if (from.isEmpty() || !RoleMapper.KNOWN.contains(to)) {
                throw new IllegalStateException("OIDC_ROLE_MAP entry '" + pair.trim()
                        + "' must look like provider-role=admin|creator|respondent");
            }
            out.put(from.toLowerCase(Locale.ROOT), to);
        }
        return out;
    }

    /** The client secret from the environment, else from the secret file; empty when neither is set. */
    public String resolvedClientSecret() {
        if (StringUtils.hasText(clientSecret)) {
            return clientSecret;
        }
        if (StringUtils.hasText(clientSecretFile)) {
            try {
                return Files.readString(Path.of(clientSecretFile.trim()), StandardCharsets.UTF_8).trim();
            } catch (IOException e) {
                throw new IllegalStateException("OIDC_CLIENT_SECRET_FILE cannot be read: " + clientSecretFile, e);
            }
        }
        return "";
    }

    /** Fails fast on a half-configured provider. Standalone (no issuer) is valid. */
    public void validate() {
        if (!enabled()) {
            return;
        }
        if (!StringUtils.hasText(clientId)) {
            throw new IllegalStateException("OIDC_CLIENT_ID is required when OIDC_ISSUER is set");
        }
        if (!StringUtils.hasText(resolvedClientSecret())) {
            throw new IllegalStateException("OIDC_CLIENT_SECRET (or OIDC_CLIENT_SECRET_FILE) is required when OIDC_ISSUER is set");
        }
        if (!scopeList().contains("openid")) {
            throw new IllegalStateException("OIDC_SCOPES must include openid");
        }
        roleMapping();
    }

    private static String trimSlash(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        while (t.endsWith("/")) {
            t = t.substring(0, t.length() - 1);
        }
        return t;
    }
}
