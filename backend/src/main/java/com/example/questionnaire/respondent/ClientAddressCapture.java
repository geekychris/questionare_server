package com.example.questionnaire.respondent;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.ForwardedHeaderFilter;

import java.io.IOException;
import java.util.Collections;

/**
 * Spring's {@code ForwardedHeaderFilter} (forward-headers-strategy: framework) with one addition: it first
 * records the real TCP peer and the raw forwarded-address header. The stock filter replaces
 * {@code getRemoteAddr()} with whatever X-Forwarded-For says, from any peer, and hides the header, so
 * with it alone the rate limits could be dodged by sending the header. Declaring this as the bean also
 * stops Boot registering its own copy (and keeps the capture ahead of the rewrite). {@link AbuseGuard} reads these
 * attributes and honours the header only from {@code app.respondent.trusted-proxies}.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ClientAddressCapture extends ForwardedHeaderFilter {

    static final String PEER = ClientAddressCapture.class.getName() + ".PEER";
    static final String FORWARDED = ClientAddressCapture.class.getName() + ".FORWARDED";

    private final String ipHeader;

    public ClientAddressCapture(@Value("${app.respondent.client-ip-header:}") String ipHeader) {
        this.ipHeader = ipHeader == null ? "" : ipHeader.trim();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        request.setAttribute(PEER, request.getRemoteAddr());
        if (!ipHeader.isEmpty()) {
            // several header lines are one comma-separated list, in order
            request.setAttribute(FORWARDED, String.join(",", Collections.list(request.getHeaders(ipHeader))));
        }
        super.doFilterInternal(request, response, chain);
    }
}
