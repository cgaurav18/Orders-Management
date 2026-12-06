package com.rockfort.fulfillment.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * Runs once per request, before the controllers:
 * <ol>
 *   <li>{@code X-API-Key: fk_...}       -> sales-channel client</li>
 *   <li>{@code Authorization: Bearer ..} -> logged-in user (JWT)</li>
 *   <li>neither                          -> anonymous; SecurityConfig decides if that is allowed</li>
 * </ol>
 * A present-but-invalid credential is rejected immediately with 401.
 */
public class AuthTokenFilter extends OncePerRequestFilter {

    private final JwtService jwtService;
    private final ApiKeyService apiKeyService;
    private final SecurityProblemHandler problems;

    public AuthTokenFilter(JwtService jwtService, ApiKeyService apiKeyService, SecurityProblemHandler problems) {
        this.jwtService = jwtService;
        this.apiKeyService = apiKeyService;
        this.problems = problems;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String apiKey = request.getHeader("X-API-Key");
        String authHeader = request.getHeader("Authorization");
        try {
            AuthPrincipal principal = null;
            if (apiKey != null && !apiKey.isBlank()) {
                principal = apiKeyService.authenticate(apiKey.trim());
            } else if (authHeader != null && authHeader.startsWith("Bearer ")) {
                principal = jwtService.parse(authHeader.substring(7).trim());
            }
            if (principal != null) {
                var authority = new SimpleGrantedAuthority("ROLE_" + principal.role().name());
                var authentication = new UsernamePasswordAuthenticationToken(principal, null, List.of(authority));
                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
        } catch (AuthenticationException e) {
            SecurityContextHolder.clearContext();
            problems.commence(request, response, e);
            return;
        }
        chain.doFilter(request, response);
    }
}
