package com.rockfort.fulfillment.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * First filter of every request (runs even before security, so 401s carry the id too).
 * Accepts the caller's X-Correlation-Id if it is a valid UUID, otherwise creates one,
 * and echoes it back in the response header.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        UUID id = parse(request.getHeader(Correlation.HEADER));
        Correlation.set(id);
        response.setHeader(Correlation.HEADER, id.toString());
        try {
            chain.doFilter(request, response);
        } finally {
            Correlation.clear(); // threads are reused – never leak the id into the next request
        }
    }

    private static UUID parse(String header) {
        if (header != null) {
            try {
                return UUID.fromString(header.trim());
            } catch (IllegalArgumentException ignored) {
                // invalid -> generate our own
            }
        }
        return UUID.randomUUID();
    }
}
