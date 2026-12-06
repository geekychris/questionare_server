package com.example.questionnaire.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * The one OIDC client, built from the provider's discovery document
 * ({@code /.well-known/openid-configuration}) the first time it is needed, not at startup, so
 * the app starts while the provider is down. A successful lookup is cached; a failed one is
 * retried at most every {@link #RETRY_MILLIS} ms.
 * <p>
 * Browser-facing endpoints (authorize, end session) stay as discovered. Token and JWKS endpoints
 * are the server-to-server calls: when a backchannel base differs from the issuer, they are
 * rewritten to it.
 */
public class LazyClientRegistrationRepository implements ClientRegistrationRepository {

    public static final long RETRY_MILLIS = 5_000;

    private static final Logger log = LoggerFactory.getLogger(LazyClientRegistrationRepository.class);

    /** Fetches a discovery document: URL in, JSON out. */
    @FunctionalInterface
    public interface Fetcher {
        JsonNode fetch(String url) throws IOException;
    }

    /** The provider cannot be reached or its discovery document is unusable; the caller may retry later. */
    public static class UnavailableException extends RuntimeException {
        public UnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final OidcSettings settings;
    private final String clientSecret;
    private final Fetcher fetcher;
    private final LongSupplier clock;

    private volatile ClientRegistration registration;
    private long lastFailureAt;
    private UnavailableException lastFailure;

    public LazyClientRegistrationRepository(OidcSettings settings) {
        this(settings, httpFetcher(), System::currentTimeMillis);
    }

    public LazyClientRegistrationRepository(OidcSettings settings, Fetcher fetcher, LongSupplier clock) {
        this.settings = settings;
        this.clientSecret = settings.resolvedClientSecret();
        this.fetcher = fetcher;
        this.clock = clock;
    }

    @Override
    public ClientRegistration findByRegistrationId(String registrationId) {
        if (!OidcSettings.REGISTRATION_ID.equals(registrationId)) {
            return null;
        }
        ClientRegistration r = registration;
        return r != null ? r : load();
    }

    private synchronized ClientRegistration load() {
        if (registration != null) {
            return registration;
        }
        long now = clock.getAsLong();
        if (lastFailure != null && now - lastFailureAt < RETRY_MILLIS) {
            throw lastFailure;
        }
        String url = settings.backchannelBase() + "/.well-known/openid-configuration";
        try {
            registration = build(fetcher.fetch(url));
            lastFailure = null;
            log.info("OIDC discovery ok issuer={} client={}", settings.issuerBase(), settings.clientId());
            return registration;
        } catch (IOException | RuntimeException e) {
            lastFailureAt = now;
            lastFailure = new UnavailableException("OIDC provider unavailable (discovery at " + url + " failed: "
                    + e.getMessage() + ")", e);
            log.warn("{}", lastFailure.getMessage());
            throw lastFailure;
        }
    }

    private ClientRegistration build(JsonNode doc) throws IOException {
        String issuer = settings.issuerBase();
        String docIssuer = text(doc, "issuer");
        if (docIssuer == null || !trimSlash(docIssuer).equals(issuer)) {
            throw new IOException("discovery issuer '" + docIssuer + "' does not match OIDC_ISSUER");
        }
        String authorize = required(doc, "authorization_endpoint");
        String token = required(doc, "token_endpoint");
        String jwks = required(doc, "jwks_uri");

        ClientRegistration.Builder b = ClientRegistration.withRegistrationId(OidcSettings.REGISTRATION_ID)
                .clientId(settings.clientId())
                .clientSecret(clientSecret)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .scope(settings.scopeList())
                .issuerUri(issuer)
                .authorizationUri(authorize)
                .tokenUri(toBackchannel(token))
                .jwkSetUri(toBackchannel(jwks))
                .userNameAttributeName("sub")
                .clientName(OidcSettings.REGISTRATION_ID);
        String userinfo = text(doc, "userinfo_endpoint");
        if (userinfo != null) {
            b.userInfoUri(toBackchannel(userinfo));
        }
        String endSession = text(doc, "end_session_endpoint");
        if (endSession != null) {
            b.providerConfigurationMetadata(Map.of("end_session_endpoint", endSession));
        }
        return b.build();
    }

    /** Server-to-server URLs go to the backchannel base when it differs from the issuer. */
    private String toBackchannel(String url) {
        String issuer = settings.issuerBase();
        String back = settings.backchannelBase();
        if (!back.equals(issuer) && (url.equals(issuer) || url.startsWith(issuer + "/"))) {
            return back + url.substring(issuer.length());
        }
        return url;
    }

    private static String required(JsonNode doc, String field) throws IOException {
        String v = text(doc, field);
        if (v == null) {
            throw new IOException("discovery document has no " + field);
        }
        return v;
    }

    private static String text(JsonNode doc, String field) {
        JsonNode n = doc.get(field);
        return n != null && n.isTextual() && !n.asText().isBlank() ? n.asText() : null;
    }

    private static String trimSlash(String s) {
        String t = s.trim();
        while (t.endsWith("/")) {
            t = t.substring(0, t.length() - 1);
        }
        return t;
    }

    private static Fetcher httpFetcher() {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        ObjectMapper json = new ObjectMapper();
        return url -> {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).GET().build();
            try {
                HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() != 200) {
                    throw new IOException("HTTP " + res.statusCode());
                }
                return json.readTree(res.body());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
        };
    }
}
