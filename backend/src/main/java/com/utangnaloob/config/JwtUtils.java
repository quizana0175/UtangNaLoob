package com.utangnaloob.config;

import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Date;

/**
 * Issues and checks the short-lived access tokens (JWT, HS512). The signing secret comes only from the
 * JWT_SECRET environment variable (or backend/.env); it is never stored in the repository. Without it a
 * random secret is generated at startup, so tokens stop working after every restart.
 */
@Component
public class JwtUtils {

    private static final Logger logger = LoggerFactory.getLogger(JwtUtils.class);

    /** Outcome of checking a token, so the 401 response can say "session expired" when that is the reason. */
    public enum TokenStatus { VALID, EXPIRED, INVALID }

    private final SecretKey signingKey;
    private final long jwtExpirationMs;

    public JwtUtils(@Value("${utangnaloob.app.jwtSecret:}") String jwtSecret,
                    @Value("${utangnaloob.app.jwtExpirationMs:900000}") long jwtExpirationMs) {
        this.jwtExpirationMs = jwtExpirationMs;
        this.signingKey = buildKey(jwtSecret);
    }

    private static SecretKey buildKey(String secret) {
        if (secret == null || secret.isBlank()) {
            logger.warn("JWT_SECRET is not set: using a random signing key for this run. "
                    + "Everyone is signed out when the backend restarts. Set JWT_SECRET in backend/.env.");
            byte[] random = new byte[64];
            new SecureRandom().nextBytes(random);
            return Keys.hmacShaKeyFor(random);
        }
        byte[] keyBytes;
        try {
            keyBytes = Decoders.BASE64.decode(secret);
        } catch (RuntimeException e) {
            keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        }
        if (keyBytes.length < 64) {
            // HS512 needs at least 512 bits; fail at startup rather than on the first login.
            throw new IllegalStateException("JWT_SECRET must be at least 64 bytes long (512 bits).");
        }
        return Keys.hmacShaKeyFor(keyBytes);
    }

    public long getExpirationMs() {
        return jwtExpirationMs;
    }

    public String generateJwtToken(Authentication authentication) {
        UserDetailsImpl userPrincipal = (UserDetailsImpl) authentication.getPrincipal();
        return generateTokenFromEmail(userPrincipal.getUsername());
    }

    public String generateTokenFromEmail(String email) {
        Date now = new Date();
        return Jwts.builder()
                .subject(email)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + jwtExpirationMs))
                .signWith(signingKey)
                .compact();
    }

    public String getUserNameFromJwtToken(String token) {
        return Jwts.parser().verifyWith(signingKey).build()
                .parseSignedClaims(token).getPayload().getSubject();
    }

    public TokenStatus checkToken(String authToken) {
        try {
            Jwts.parser().verifyWith(signingKey).build().parseSignedClaims(authToken);
            return TokenStatus.VALID;
        } catch (ExpiredJwtException e) {
            logger.debug("JWT token is expired: {}", e.getMessage());
            return TokenStatus.EXPIRED;
        } catch (JwtException | IllegalArgumentException e) {
            logger.warn("Rejected invalid JWT token: {}", e.getMessage());
            return TokenStatus.INVALID;
        }
    }

    public boolean validateJwtToken(String authToken) {
        return checkToken(authToken) == TokenStatus.VALID;
    }
}
