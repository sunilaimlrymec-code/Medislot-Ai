package com.medislot.gateway.config;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Set;
import java.util.regex.Pattern;

import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtGrantedAuthoritiesConverterAdapter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

@Configuration(proxyBeanMethods = false)
public class IdentitySecurityConfiguration {
    private static final Set<String> ROLES = Set.of("PATIENT", "DOCTOR", "ADMIN");
    private static final Pattern USER_ID =
            Pattern.compile("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}");

    @Bean
    ReactiveJwtDecoder jwtDecoder(@Value("${JWT_SIGNING_KEY}") String encodedKey,
            @Value("${PATIENT_SERVICE_URL:http://localhost:8081}") String patientServiceUrl) {
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(encodedKey);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("JWT_SIGNING_KEY must contain a Base64-encoded random key.");
        }
        if (decoded.length < 32) {
            throw new IllegalStateException("JWT_SIGNING_KEY must contain at least 32 random bytes.");
        }
        var key = new SecretKeySpec(decoded, "HmacSHA256");
        var decoder = NimbusReactiveJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtIssuerValidator("https://medislot.local/patient-service"),
                new JwtTimestampValidator(Duration.ZERO),
                jwt -> {
                    String role = jwt.getClaimAsString("role");
                    if (jwt.getExpiresAt() != null
                            && jwt.getAudience() != null && jwt.getAudience().contains("medislot-api")
                            && jwt.getSubject() != null && USER_ID.matcher(jwt.getSubject()).matches()
                            && role != null && ROLES.contains(role)) {
                        return OAuth2TokenValidatorResult.success();
                    }
                    return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
                }));
        var accounts = WebClient.create(patientServiceUrl);
        return token -> decoder.decode(token).flatMap(jwt -> {
            if (!"PATIENT".equals(jwt.getClaimAsString("role"))) { return Mono.just(jwt); }
            return accounts.get().uri("/internal/v1/accounts/me")
                    .headers(headers -> headers.setBearerAuth(token))
                    .exchangeToMono(response -> response.statusCode().value() == 200
                            ? Mono.just(jwt) : Mono.error(new BadJwtException("Patient session was rejected.")))
                    .timeout(Duration.ofSeconds(3))
                    .onErrorMap(error -> new BadJwtException("Patient session could not be verified."));
        });
    }

    @Bean
    SecurityWebFilterChain gatewaySecurity(ServerHttpSecurity http) {
        var authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("role");
        authorities.setAuthorityPrefix("ROLE_");
        var authentication = new ReactiveJwtAuthenticationConverter();
        authentication.setJwtGrantedAuthoritiesConverter(new ReactiveJwtGrantedAuthoritiesConverterAdapter(authorities));
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .requestCache(ServerHttpSecurity.RequestCacheSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .authorizeExchange(access -> access
                        .pathMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .pathMatchers(HttpMethod.POST, "/api/v1/auth/register", "/api/v1/auth/login").permitAll()
                        .pathMatchers(HttpMethod.GET, "/api/v1/patients/me").authenticated()
                        .pathMatchers(HttpMethod.POST, "/api/v1/admin/doctor-accounts").authenticated()
                        .pathMatchers("/api/v1/admin/patients", "/api/v1/admin/patients/**").hasRole("ADMIN")
                        .pathMatchers(HttpMethod.GET, "/api/v1/doctors/me").hasRole("DOCTOR")
                        .pathMatchers(HttpMethod.GET, "/api/v1/doctors", "/api/v1/doctors/{doctorId}").authenticated()
                        .pathMatchers(HttpMethod.POST, "/api/v1/doctors", "/api/v1/doctors/{doctorId}/schedule",
                                "/api/v1/doctors/{doctorId}/schedule/publication").hasRole("DOCTOR")
                        .pathMatchers(HttpMethod.PATCH, "/api/v1/doctors/{doctorId}").hasRole("DOCTOR")
                        .pathMatchers(HttpMethod.GET, "/api/v1/doctors/{doctorId}/schedule").hasRole("DOCTOR")
                        .pathMatchers(HttpMethod.PUT, "/api/v1/doctors/{doctorId}/schedule/{scheduleId}").hasRole("DOCTOR")
                        .pathMatchers(HttpMethod.DELETE, "/api/v1/doctors/{doctorId}/schedule/{scheduleId}").hasRole("DOCTOR")
                        .pathMatchers(HttpMethod.GET, "/api/v1/slots", "/api/v1/appointments").authenticated()
                        .pathMatchers(HttpMethod.POST, "/api/v1/appointments").hasRole("PATIENT")
                        .pathMatchers(HttpMethod.POST, "/api/v1/assistant/messages").hasRole("PATIENT")
                        .pathMatchers(HttpMethod.POST, "/api/v1/appointment-proposals/{id}/confirm").hasRole("PATIENT")
                        .pathMatchers(HttpMethod.POST, "/api/v1/appointments/{id}/cancel",
                                "/api/v1/appointments/{id}/reschedule").hasAnyRole("PATIENT", "ADMIN")
                        .pathMatchers(HttpMethod.POST, "/api/v1/appointments/{id}/complete").hasRole("DOCTOR")
                        .pathMatchers(HttpMethod.GET, "/api/v1/bills").hasRole("PATIENT")
                        .pathMatchers(HttpMethod.GET, "/api/v1/bills/{id}").hasAnyRole("PATIENT", "ADMIN")
                        .pathMatchers(HttpMethod.POST, "/api/v1/bills/{id}/payments").hasRole("PATIENT")
                        .pathMatchers(HttpMethod.GET, "/api/v1/admin/bills").hasRole("ADMIN")
                        .anyExchange().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((exchange, failure) -> unauthorized(exchange))
                        .accessDeniedHandler((exchange, failure) -> problem(exchange, HttpStatus.FORBIDDEN,
                                "FORBIDDEN", "Access is forbidden.")))
                .oauth2ResourceServer(resource -> resource
                        .authenticationEntryPoint((exchange, failure) -> unauthorized(exchange))
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(authentication)))
                .build();
    }

    private Mono<Void> unauthorized(ServerWebExchange exchange) {
        exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        return problem(exchange, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "A valid access token is required.");
    }

    private Mono<Void> problem(ServerWebExchange exchange, HttpStatus status, String code, String detail) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        var body = """
                {"type":"about:blank","status":%d,"title":"%s","code":"%s","detail":"%s"}
                """.formatted(status.value(), status.getReasonPhrase(), code, detail);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8))));
    }
}
