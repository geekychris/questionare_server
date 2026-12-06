package com.example.questionnaire.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Answers 503 with a plain message when a sign-in request needs the provider and discovery has failed.
 * (Spring's redirect filter would turn the same failure into a bare 500.)
 */
public class OidcUnavailableFilter extends OncePerRequestFilter {

    private final ClientRegistrationRepository registrations;

    public OidcUnavailableFilter(ClientRegistrationRepository registrations) {
        this.registrations = registrations;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !(path.startsWith("/oauth2/authorization/") || path.startsWith("/login/oauth2/code/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            registrations.findByRegistrationId(OidcSettings.REGISTRATION_ID);
            chain.doFilter(request, response);
        } catch (LazyClientRegistrationRepository.UnavailableException e) {
            if (response.isCommitted()) {
                throw e;
            }
            response.resetBuffer();
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            response.setHeader("Retry-After", "5");
            response.setContentType("text/html;charset=UTF-8");
            response.getOutputStream().write(("<!doctype html><meta charset=utf-8><title>Sign-in unavailable</title>"
                    + "<h1>Sign-in unavailable</h1><p>The sign-in provider cannot be reached right now. "
                    + "Try again in a moment.</p>").getBytes(StandardCharsets.UTF_8));
        }
    }
}
