package com.medislot.patient.security;

import java.time.Instant;
import java.util.List;

import com.medislot.patient.dto.TokenResponse;
import com.medislot.patient.entity.UserAccount;
import com.medislot.patient.entity.Role;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

@Component
public class AccessTokens {
    public static final String ISSUER = "https://medislot.local/patient-service";
    public static final String AUDIENCE = "medislot-api";
    public static final String PATIENT_REVISION = "patient_revision";
    private static final long LIFETIME_SECONDS = 900;

    private final JwtEncoder encoder;

    public AccessTokens(JwtEncoder encoder) {
        this.encoder = encoder;
    }

    public TokenResponse issue(UserAccount account) {
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .audience(List.of(AUDIENCE))
                .subject(account.getId())
                .issuedAt(now)
                .expiresAt(now.plusSeconds(LIFETIME_SECONDS))
                .claim("role", account.getRole().name());
        if (account.getRole() == Role.PATIENT && account.getSessionRevision() != null) {
            claims.claim(PATIENT_REVISION, account.getSessionRevision());
        }
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        String token = encoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
        return new TokenResponse(token, "Bearer", LIFETIME_SECONDS);
    }
}
