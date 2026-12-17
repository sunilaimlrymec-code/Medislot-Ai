package com.medislot.mcp.config;

import java.time.Duration;
import java.util.Base64;
import java.util.Set;
import java.util.regex.Pattern;

import javax.crypto.spec.SecretKeySpec;
import com.medislot.mcp.client.PatientSessionClient;
import feign.FeignException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
public class McpSecurity {
    private static final Set<String> ROLES = Set.of("PATIENT", "DOCTOR", "ADMIN");
    private static final Pattern USER_ID =
            Pattern.compile("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}");

    @Bean
    JwtDecoder jwtDecoder(@Value("${JWT_SIGNING_KEY}") String encodedKey, PatientSessionClient accounts) {
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(encodedKey);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("JWT_SIGNING_KEY must contain a Base64-encoded random key.");
        }
        if (decoded.length < 32) {
            throw new IllegalStateException("JWT_SIGNING_KEY must contain at least 32 random bytes.");
        }
        var signingKey = new SecretKeySpec(decoded, "HmacSHA256");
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
                try { accounts.verify("Bearer " + token); }
                catch (FeignException failure) { throw new BadJwtException("Patient session could not be verified."); }
            }
            return jwt;
        };
    }

    @Bean
    SecurityFilterChain mcpSecurityFilterChain(HttpSecurity http, JwtDecoder decoder) throws Exception {
        return http.csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(access -> access
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.POST, "/mcp").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(resource -> resource.jwt(jwt -> jwt.decoder(decoder)))
                .build();
    }
}
