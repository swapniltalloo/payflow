package com.payments.demo.common.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Optional;

/**
 * Authenticates incoming requests via {@code Authorization: Bearer <jwt>} or {@code X-API-Key}.
 */
@Component
public class JwtAndApiKeyAuthenticationFilter extends OncePerRequestFilter {

    public static final String API_KEY_HEADER = "X-API-Key";
    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtService jwtService;
    private final ObjectProvider<ApiKeyAuthenticationResolver> apiKeyResolverProvider;

    public JwtAndApiKeyAuthenticationFilter(
            JwtService jwtService,
            ObjectProvider<ApiKeyAuthenticationResolver> apiKeyResolverProvider
    ) {
        this.jwtService = jwtService;
        this.apiKeyResolverProvider = apiKeyResolverProvider;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        if (SecurityContextHolder.getContext().getAuthentication() == null) {
            resolvePrincipal(request).ifPresent(principal -> {
                UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                        principal,
                        null,
                        principal.authorities()
                );
                SecurityContextHolder.getContext().setAuthentication(auth);
            });
        }
        filterChain.doFilter(request, response);
    }

    private Optional<MerchantPrincipal> resolvePrincipal(HttpServletRequest request) {
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authHeader != null && authHeader.startsWith(BEARER_PREFIX)) {
            String token = authHeader.substring(BEARER_PREFIX.length()).trim();
            if (!token.isEmpty()) {
                return jwtService.parseToken(token);
            }
        }

        String apiKey = request.getHeader(API_KEY_HEADER);
        ApiKeyAuthenticationResolver resolver = apiKeyResolverProvider.getIfAvailable();
        if (apiKey != null && !apiKey.isBlank() && resolver != null) {
            return resolver.authenticateApiKey(apiKey.trim());
        }

        return Optional.empty();
    }
}
