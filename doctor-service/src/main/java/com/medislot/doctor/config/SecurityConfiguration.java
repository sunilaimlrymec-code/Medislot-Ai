package com.medislot.doctor.config;

import java.time.Duration;
import java.util.Base64;
import java.util.Set;
import java.util.regex.Pattern;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import com.medislot.doctor.client.PatientIdentityClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

import java.io.IOException;

@Configuration(proxyBeanMethods = false)
public class SecurityConfiguration {
    private static final Set<String> ROLES = Set.of("PATIENT", "DOCTOR", "ADMIN");
    private static final Pattern USER_ID =
            Pattern.compile("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}");

    @Bean
    SecretKey signingKey(@Value("${JWT_SIGNING_KEY}") String encodedKey) {
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(encodedKey);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("JWT_SIGNING_KEY must contain a Base64-encoded random key.");
        }
        if (decoded.length < 32) {
            throw new IllegalStateException("JWT_SIGNING_KEY must contain at least 32 random bytes.");
        }
        return new SecretKeySpec(decoded, "HmacSHA256");
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey signingKey, PatientIdentityClient accounts) {
        var decoder = NimbusJwtDecoder.withSecretKey(signingKey).macAlgorithm(MacAlgorithm.HS256).build();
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
        return token -> {
            var jwt = decoder.decode(token);
            if ("PATIENT".equals(jwt.getClaimAsString("role"))) {
                try { accounts.verifyPatient("Bearer " + token); }
                catch (FeignException failure) { throw new BadJwtException("Patient session could not be verified."); }
            }
            return jwt;
        };
    }

    @Bean
    SecurityFilterChain doctorSecurity(HttpSecurity http) throws Exception {
        var authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("role");
        authorities.setAuthorityPrefix("ROLE_");
        var authentication = new JwtAuthenticationConverter();
        authentication.setJwtGrantedAuthoritiesConverter(authorities);

        return http
                .csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(access -> access
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/doctors/me").hasRole("DOCTOR")
                        .requestMatchers(HttpMethod.GET, "/api/v1/doctors", "/api/v1/doctors/{doctorId}").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/doctors", "/api/v1/doctors/{doctorId}/schedule",
                                "/api/v1/doctors/{doctorId}/schedule/publication").hasRole("DOCTOR")
                        .requestMatchers(HttpMethod.PATCH, "/api/v1/doctors/{doctorId}").hasRole("DOCTOR")
                        .requestMatchers(HttpMethod.GET, "/api/v1/doctors/{doctorId}/schedule").hasRole("DOCTOR")
                        .requestMatchers(HttpMethod.PUT, "/api/v1/doctors/{doctorId}/schedule/{scheduleId}").hasRole("DOCTOR")
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/doctors/{doctorId}/schedule/{scheduleId}").hasRole("DOCTOR")
                        .requestMatchers(HttpMethod.GET, "/internal/v1/doctors/me").hasRole("DOCTOR")
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, failure) -> unauthorized(response))
                        .accessDeniedHandler((request, response, failure) -> problem(response, 403,
                                "Forbidden", "FORBIDDEN", "Access is forbidden.")))
                .oauth2ResourceServer(resource -> resource
                        .authenticationEntryPoint((request, response, failure) -> unauthorized(response))
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(authentication)))
                .build();
    }

    private void unauthorized(HttpServletResponse response) throws IOException {
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        problem(response, 401, "Unauthorized", "UNAUTHORIZED", "A valid access token is required.");
    }

    private void problem(HttpServletResponse response, int status, String title, String code, String detail)
            throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter().write("""
                {"type":"about:blank","status":%d,"title":"%s","code":"%s","detail":"%s"}
                """.formatted(status, title, code, detail));
    }
}
