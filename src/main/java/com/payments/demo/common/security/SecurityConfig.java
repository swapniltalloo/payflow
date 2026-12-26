package com.payments.demo.common.security;

import com.payments.demo.common.api.ApiError;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;

/**
 * Stateless Spring Security configuration supporting JWT Bearer tokens and hashed API keys.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtAndApiKeyAuthenticationFilter authFilter,
            RateLimitFilter rateLimitFilter,
            ObjectMapper objectMapper,
            @Value("${app.security.public-metrics:false}") boolean publicMetrics
    ) throws Exception {
        AuthenticationEntryPoint unauthorizedHandler = (request, response, ex) ->
                writeError(response, objectMapper, HttpStatus.UNAUTHORIZED, "Authentication required", request);
        AccessDeniedHandler forbiddenHandler = (request, response, ex) ->
                writeError(response, objectMapper, HttpStatus.FORBIDDEN, "Access denied", request);

        return http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // The web app keeps its token in the browser, so only our own scripts may run on the page.
                .headers(headers -> headers.contentSecurityPolicy(csp -> csp.policyDirectives(
                        "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; "
                                + "object-src 'none'; base-uri 'none'; frame-ancestors 'none'")))
                .exceptionHandling(eh -> eh
                        .authenticationEntryPoint(unauthorizedHandler)
                        .accessDeniedHandler(forbiddenHandler)
                )
                .authorizeHttpRequests(auth -> auth
                        // Internal error forwards must not be answered with a misleading 401.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health/**", "/health", "/api/v1/auth/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/", "/index.html", "/app/**", "/api/v1/sandbox").permitAll()
                        .requestMatchers(HttpMethod.HEAD, "/", "/index.html", "/app/**").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers("/actuator/prometheus").access((authentication, context) ->
                                new AuthorizationDecision(publicMetrics
                                        || authentication.get().getAuthorities().stream()
                                        .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()))))
                        .requestMatchers(HttpMethod.POST, "/api/v1/webhooks/**").permitAll()
                        .requestMatchers("/api/v1/audit-logs/**", "/api/v1/reconciliation/**").hasAnyRole("ADMIN", "AUDITOR")
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        .requestMatchers(
                                "/api/v1/payments/**",
                                "/api/v1/refunds/**",
                                "/api/v1/ledger/**",
                                "/api/v1/sandbox/**",
                                "/api/v1/api-keys/**"
                        ).hasAnyRole("MERCHANT", "ADMIN")
                        .anyRequest().authenticated()
                )
                .addFilterBefore(authFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(rateLimitFilter, JwtAndApiKeyAuthenticationFilter.class)
                .build();
    }

    private static void writeError(
            HttpServletResponse response,
            ObjectMapper objectMapper,
            HttpStatus status,
            String message,
            HttpServletRequest request
    ) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        ApiError error = ApiError.of(
                status.value(),
                status.getReasonPhrase(),
                message,
                request.getRequestURI()
        );
        objectMapper.writeValue(response.getOutputStream(), error);
    }
}
