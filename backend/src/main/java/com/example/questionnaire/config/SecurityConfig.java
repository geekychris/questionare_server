package com.example.questionnaire.config;

import com.example.questionnaire.security.ApiTokenFilter;
import com.example.questionnaire.security.ApiTokens;
import com.example.questionnaire.security.AuthModes;
import com.example.questionnaire.security.LazyClientRegistrationRepository;
import com.example.questionnaire.security.OidcRoleUserService;
import com.example.questionnaire.security.OidcUnavailableFilter;
import com.example.questionnaire.security.SignInLog;
import com.example.questionnaire.security.OidcSettings;
import com.example.questionnaire.security.PortFollowingAuthorizationRequestResolver;
import com.example.questionnaire.security.PortFollowingLogoutSuccessHandler;
import com.vaadin.flow.spring.security.VaadinWebSecurity;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

import java.nio.charset.StandardCharsets;

import static org.springframework.security.web.util.matcher.AntPathRequestMatcher.antMatcher;

/**
 * Security model (README "Authentication", docs/RESPONDENTS.md):
 * <ul>
 *   <li>Admin/creator UI (Vaadin, {@code /}) and JSON API ({@code /api/**}): signed in through a
 *       standard OIDC provider (registrationId {@code oidc}, discovered lazily; roles from the
 *       configured claim), through local accounts, or both. See {@link AuthModes}.</li>
 *   <li>Respondent surface {@code /r/**}: public; the controller enforces per-campaign
 *       {@code requireLogin} and token state.</li>
 *   <li>{@code /actuator/health} and {@code GET /api/mail/status} ({@code {enabled}}): public for probes.</li>
 * </ul>
 * Browsers without a session are redirected to {@code /oauth2/authorization/oidc} (OIDC only) or
 * {@code /login} (local accounts on); {@code /api/**} and the respondent JSON calls answer 401 instead.
 * <p>
 * CSRF: on for everything except Vaadin's internal requests (Vaadin has its own token) and the
 * respondent submit {@code POST /r/{token}/responses}, which instead requires
 * {@code Content-Type: application/json} plus the custom {@code X-Respondent: 1} header —
 * neither can be sent cross-site without a CORS preflight, and no CORS is allowed.
 * JSON API clients fetch the token from {@code GET /api/csrf} and send it as {@code X-CSRF-TOKEN}.
 * <p>
 * Machines: {@code Authorization: Bearer <token>} on {@code /api/**}, for a token in {@code API_TOKENS}
 * ({@link ApiTokenFilter}), acts as {@code api:<label>} with the creator role, for that request only.
 * Only requests the filter actually authenticated skip CSRF (they carry no cookies).
 */
@EnableWebSecurity
@Configuration
@EnableConfigurationProperties(OidcSettings.class)
public class SecurityConfig extends VaadinWebSecurity {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    /** Requests that get a 401 rather than a login redirect. */
    public static final RequestMatcher API_REQUESTS = new OrRequestMatcher(
            antMatcher("/api/**"),
            antMatcher("/r/*/form"),
            antMatcher("/r/*/responses"),
            antMatcher("/r/k/*/form"),
            antMatcher("/r/k/*/draft"),
            antMatcher("/r/k/*/responses"));

    private final OidcSettings oidc;
    private final ObjectProvider<ClientRegistrationRepository> registrations;
    private final ObjectProvider<UserDetailsService> localUsers;
    private final boolean oidcOn;
    private final boolean localOn;
    private final ApiTokens apiTokens;

    public SecurityConfig(OidcSettings oidc,
                          ObjectProvider<ClientRegistrationRepository> registrations,
                          ObjectProvider<UserDetailsService> localUsers,
                          @Value("${app.auth.local-login:false}") boolean localLogin,
                          ApiTokens apiTokens) {
        this.oidc = oidc;
        this.registrations = registrations;
        this.localUsers = localUsers;
        this.oidcOn = AuthModes.oidc(oidc);
        this.localOn = AuthModes.local(oidc, localLogin);
        this.apiTokens = apiTokens;
    }

    @Override
    protected void configure(HttpSecurity http) throws Exception {
        http.authorizeHttpRequests(a -> a
                .requestMatchers(antMatcher("/actuator/health"), antMatcher("/actuator/health/**")).permitAll()
                .requestMatchers(antMatcher("/r/**")).permitAll()
                .requestMatchers(antMatcher("/error")).permitAll()
                // Only {enabled}: lets probes and the deploy's smoke test see whether invites can be emailed.
                .requestMatchers(antMatcher(HttpMethod.GET, "/api/mail/status")).permitAll()
                .requestMatchers(antMatcher("/actuator/**")).denyAll()
                .requestMatchers(antMatcher("/api/me"), antMatcher("/api/csrf")).authenticated()
                // Local accounts (present only in local mode): own password for anyone, account admin for admins.
                .requestMatchers(antMatcher(HttpMethod.POST, "/api/me/password")).authenticated()
                .requestMatchers(antMatcher("/api/local-accounts/**"), antMatcher("/api/local-accounts")).hasRole("ADMIN")
                .requestMatchers(antMatcher(HttpMethod.DELETE, "/api/campaigns/*")).hasRole("ADMIN")
                // The survey builder page and its modules: signed-in admins and creators only.
                .requestMatchers(antMatcher("/builder"), antMatcher("/builder/**")).hasAnyRole("ADMIN", "CREATOR")
                .requestMatchers(antMatcher("/api/responses/**")).hasRole("ADMIN")
                // Operations on the event outbox and the published data contract (SURVEY-4): admins only.
                .requestMatchers(antMatcher("/api/admin/**")).hasRole("ADMIN")
                // The opt-out list: creators may add an address (POST), only admins read or remove entries.
                .requestMatchers(antMatcher(HttpMethod.GET, "/api/suppressions"), antMatcher(HttpMethod.DELETE, "/api/suppressions/**")).hasRole("ADMIN")
                .requestMatchers(antMatcher("/api/**")).hasAnyRole("ADMIN", "CREATOR")
                // Admin UI routes (Vaadin views also carry @RolesAllowed).
                .requestMatchers(antMatcher("/"), antMatcher("/campaigns/**"), antMatcher("/surveys/**")).hasAnyRole("ADMIN", "CREATOR"));

        // API calls get 401; every other unauthenticated request goes to the login (explicitly, so
        // it does not depend on the client's Accept header).
        String loginUrl = localOn ? "/login" : "/oauth2/authorization/" + OidcSettings.REGISTRATION_ID;
        http.exceptionHandling(e -> e
                .defaultAuthenticationEntryPointFor(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED), API_REQUESTS)
                .defaultAuthenticationEntryPointFor(new LoginUrlAuthenticationEntryPoint(loginUrl), AnyRequestMatcher.INSTANCE));

        http.addFilterBefore(new ApiTokenFilter(apiTokens), CsrfFilter.class);
        http.csrf(c -> c.ignoringRequestMatchers(
                antMatcher(HttpMethod.POST, "/r/*/responses"),
                // Personal links (SURVEY-3): same header-and-JSON rule; the unsubscribe post is authorised by its secret token.
                antMatcher(HttpMethod.POST, "/r/k/*/responses"),
                antMatcher(HttpMethod.PUT, "/r/k/*/draft"),
                antMatcher(HttpMethod.POST, "/r/u/*"),
                request -> Boolean.TRUE.equals(request.getAttribute(ApiTokenFilter.ATTRIBUTE))));

        http.headers(h -> h.frameOptions(f -> f.sameOrigin()));

        oidc.validate();
        if (oidcOn) {
            ClientRegistrationRepository repo = registrations.getObject();
            http.addFilterBefore(new OidcUnavailableFilter(repo), OAuth2AuthorizationRequestRedirectFilter.class);
            http.oauth2Login(o -> o
                    .authorizationEndpoint(ae -> ae.authorizationRequestResolver(
                            new PortFollowingAuthorizationRequestResolver(repo, oidc.issuerBase())))
                    .userInfoEndpoint(u -> u.oidcUserService(
                            new OidcRoleUserService(oidc.rolesClaimName(), oidc.roleMapping())))
                    .failureHandler(loginFailureHandler()));
            http.logout(l -> l.logoutSuccessHandler(new PortFollowingLogoutSuccessHandler(repo, oidc.issuerBase())));
        }
        if (localOn) {
            http.userDetailsService(localUsers.getObject());
            http.formLogin(f -> f.permitAll());
            if (!oidcOn) {
                http.logout(l -> l.logoutSuccessUrl("/"));
            }
        }

        // Vaadin's defaults: framework requests permitted, Vaadin CSRF, request cache,
        // view access control, and finally anyRequest().authenticated().
        super.configure(http);
    }

    /** A login without any questionnaire role (or any other failure) ends on a plain 403 page, not a loop. */
    private static AuthenticationFailureHandler loginFailureHandler() {
        return (request, response, exception) -> {
            String code = exception instanceof OAuth2AuthenticationException o ? o.getError().getErrorCode() : "login_failed";
            // A refusal for lack of a role was already logged with sub and username; log the rest here.
            if (!OidcRoleUserService.ACCESS_DENIED.equals(code)) {
                SignInLog.failed("oidc", null, code);
            }
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("text/html;charset=UTF-8");
            String msg = OidcRoleUserService.ACCESS_DENIED.equals(code)
                    ? "Your account has no role in the questionnaire app."
                    : "Sign-in failed.";
            response.getOutputStream().write(("<!doctype html><meta charset=utf-8><title>Access denied</title>"
                    + "<h1>Access denied</h1><p>" + msg + "</p>").getBytes(StandardCharsets.UTF_8));
        };
    }

    /** The OIDC client: built from discovery on first use, so the app starts while the provider is down. */
    @Bean
    @Conditional(AuthModes.OidcOn.class)
    public ClientRegistrationRepository clientRegistrationRepository(OidcSettings settings) {
        settings.validate();
        log.info("OIDC client '{}' issuer={} backchannel={} scopes={} rolesClaim={}", settings.clientId(),
                settings.issuerBase(), settings.backchannelBase(), settings.scopeList(), settings.rolesClaimName());
        return new LazyClientRegistrationRepository(settings);
    }
}
