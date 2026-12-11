package com.curtinhonestly.backend.security;

import io.jsonwebtoken.*;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

@Component
@Slf4j
public class JwtUtil {

    private final Key secretKey;

    // SHA-256 of the signing secret that was committed to this project's public git
    // history (removed in a later commit). If a deployment still uses it, tokens are
    // forgeable, so the prod profile refuses to start and other profiles warn. Only
    // the hash is kept here so the source no longer repeats the secret itself.
    private static final String LEAKED_SECRET_SHA256 =
            "732bd61d9c998966ec8e696c6efa40c9c56e053f47dd1aa8879cc4f2d2186da3";

    @Autowired
    public JwtUtil(@Value("${jwt.secret}") String jwtSecret, Environment environment) {
        this(jwtSecret, environment.acceptsProfiles(Profiles.of("prod")));
    }

    public JwtUtil(String jwtSecret) {
        this(jwtSecret, false);
    }

    JwtUtil(String jwtSecret, boolean production) {
        // Keys.hmacShaKeyFor already rejects secrets under 256 bits. The leaked secret
        // is long enough to pass that, so check it by value. Under the prod profile a
        // match is fatal: anyone who has read the public history can forge any token,
        // admin included, so serving traffic with it is worse than not starting. Other
        // profiles only warn, so local and test setups keep working.
        if (isLeakedSecret(jwtSecret)) {
            if (production) {
                throw new IllegalStateException("jwt.secret matches the value exposed in public git history. "
                        + "Set a new JWT secret (jwt-secret) before starting the prod profile.");
            }
            log.error("SECURITY: jwt.secret matches the value exposed in public git history. "
                    + "Rotate JWT_SECRET immediately — tokens signed with it are forgeable.");
        }
        this.secretKey = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
    }

    static boolean isLeakedSecret(String jwtSecret) {
        if (jwtSecret == null) {
            return false;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(jwtSecret.getBytes(StandardCharsets.UTF_8));
            return LEAKED_SECRET_SHA256.equals(HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    // Token expiration (7 days)
    private final long jwtExpirationMs = 1000 * 60 * 60 * 24 * 7;

    public String generateToken(String email, List<String> roles) {
        return Jwts.builder()
                .setSubject(email)
                .claim("roles", roles)
                .setIssuedAt(new Date())
                .setExpiration(new Date(System.currentTimeMillis() + jwtExpirationMs))
                .signWith(secretKey)
                .compact();
    }

    // Backwards compatible: fallback method if roles aren't needed
    public String generateToken(String email) {
        return generateToken(email, List.of());
    }

    public String extractUsername(String token) {
        return extractClaim(token, Claims::getSubject);
    }

    public boolean isTokenValid(String token, String expectedUsername) {
        final String username = extractUsername(token);
        return (username.equals(expectedUsername) && !isTokenExpired(token));
    }

    public boolean isTokenExpired(String token) {
        return extractExpiration(token).before(new Date());
    }

    public Date extractExpiration(String token) {
        return extractClaim(token, Claims::getExpiration);
    }

    /**
     * When the token was issued, to whole seconds (JWT {@code iat} has no sub-second
     * precision). Compared against the account's {@code tokensValidAfter} so a password
     * reset or email change kills sessions minted before it (security audit finding #4).
     */
    public Instant extractIssuedAt(String token) {
        Date issuedAt = extractClaim(token, Claims::getIssuedAt);
        return issuedAt == null ? null : issuedAt.toInstant();
    }

    public <T> T extractClaim(String token, Function<Claims, T> claimsResolver) {
        final Claims claims = extractAllClaims(token);
        return claimsResolver.apply(claims);
    }

    public Claims extractAllClaims(String token) {
        return Jwts.parserBuilder()
                .setSigningKey(secretKey)
                .build()
                .parseClaimsJws(token)
                .getBody();
    }
}