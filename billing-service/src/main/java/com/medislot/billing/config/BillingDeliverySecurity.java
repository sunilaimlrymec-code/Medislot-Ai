package com.medislot.billing.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
public class BillingDeliverySecurity {
    @Bean
    SecurityFilterChain internalBillingSecurity(HttpSecurity http,
            @Value("${APPOINTMENT_BILLING_TOKEN:}") String configuredToken,
            @Value("${medislot.billing.delivery-mode}") String mode) throws Exception {
        boolean restMode = switch (mode) {
            case "rest" -> true;
            case "kafka" -> false;
            default -> throw new IllegalArgumentException("Billing delivery mode must be rest or kafka.");
        };
        byte[] expected = configuredToken.getBytes(StandardCharsets.UTF_8);
        return http.csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(access -> {
                    access.requestMatchers(HttpMethod.GET, "/actuator/health").permitAll();
                    if (restMode) {
                        access.requestMatchers(HttpMethod.PUT, "/internal/v1/bills/{appointmentId}")
                                .hasAuthority("ISSUE_BILL");
                    }
                    access.anyRequest().denyAll();
                })
                .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, error) -> unauthorized(response))
                        .accessDeniedHandler((request, response, error) -> problem(response, 403, "Forbidden", "FORBIDDEN")))
                .oauth2ResourceServer(resource -> resource
                        .authenticationEntryPoint((request, response, failure) -> unauthorized(response))
                        .opaqueToken(opaque -> opaque.introspector(token -> {
                            if (expected.length < 32 || !MessageDigest.isEqual(expected, token.getBytes(StandardCharsets.UTF_8))) {
                                throw new BadOpaqueTokenException("Invalid service credentials.");
                            }
                            return new DefaultOAuth2AuthenticatedPrincipal("appointment-service", Map.of("sub", "appointment-service"),
                                    List.of(new SimpleGrantedAuthority("ISSUE_BILL")));
                        })))
                .build();
    }

    private void unauthorized(HttpServletResponse response) throws IOException {
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        problem(response, 401, "Unauthorized", "UNAUTHORIZED");
    }

    private void problem(HttpServletResponse response, int status, String title, String code) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter().write("""
                {"type":"about:blank","status":%d,"title":"%s","code":"%s","detail":"Service authentication is required."}
                """.formatted(status, title, code));
    }
}
