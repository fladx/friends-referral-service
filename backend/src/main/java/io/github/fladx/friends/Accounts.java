package io.github.fladx.friends;

import static io.github.fladx.friends.Models.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class Accounts {
    private final JdbcTemplate db;
    private final SecureRandom random = new SecureRandom();
    private final Pbkdf2PasswordEncoder passwords = new Pbkdf2PasswordEncoder(
            "", 16, 600_000, Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256);
    private final String dummyHash = passwords.encode("unused-auth-placeholder");

    Accounts(JdbcTemplate db) { this.db = db; }

    @Transactional
    public Session register(Registration input) {
        UUID inviter = null;
        if (input.referralCode() != null) {
            inviter = db.query("SELECT id FROM app_user WHERE referral_code = ?",
                    (rs, row) -> rs.getObject("id", UUID.class), input.referralCode().toLowerCase(Locale.ROOT))
                    .stream().findFirst()
                    .orElseThrow(() -> new ApiError(HttpStatus.BAD_REQUEST, "INVALID_REFERRAL", "Код приглашения не найден."));
        }
        var user = new Profile(UUID.randomUUID(), input.displayName().strip());
        int rows = db.update("""
                INSERT INTO app_user(id, email, display_name, password_hash, referral_code)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT (email) DO NOTHING
                """, user.id(), normalize(input.email()), user.displayName(), passwords.encode(input.password()),
                HexFormat.of().formatHex(randomBytes(16)));
        if (rows == 0) throw new ApiError(HttpStatus.CONFLICT, "EMAIL_IN_USE", "Этот email уже зарегистрирован.");
        if (inviter != null) db.update("INSERT INTO referral(invitee_id, inviter_id) VALUES (?, ?)", user.id(), inviter);
        return newSession(user);
    }

    @Transactional
    public Session login(Login input) {
        record Credentials(Profile profile, String hash) {}
        var found = db.query("SELECT id, display_name, password_hash FROM app_user WHERE email = ?",
                (rs, row) -> new Credentials(new Profile(rs.getObject("id", UUID.class), rs.getString("display_name")),
                        rs.getString("password_hash")), normalize(input.email())).stream().findFirst();
        if (!passwords.matches(input.password(), found.map(Credentials::hash).orElse(dummyHash)) || found.isEmpty()) {
            throw ApiError.unauthorized();
        }
        db.update("DELETE FROM user_session WHERE user_id = ? AND expires_at <= now()", found.get().profile.id());
        return newSession(found.get().profile());
    }

    Profile authenticate(String authorization) {
        return db.query("""
                SELECT u.id, u.display_name FROM user_session s JOIN app_user u ON u.id = s.user_id
                WHERE s.token_hash = ? AND s.expires_at > now()
                """, (rs, row) -> new Profile(rs.getObject("id", UUID.class), rs.getString("display_name")),
                tokenHash(authorization)).stream().findFirst().orElseThrow(ApiError::unauthorized);
    }

    void logout(String authorization) {
        db.update("DELETE FROM user_session WHERE token_hash = ?", tokenHash(authorization));
    }

    ReferralCode code(UUID user) {
        return new ReferralCode(db.queryForObject("SELECT referral_code FROM app_user WHERE id = ?", String.class, user));
    }

    List<Invitee> referrals(UUID user) {
        return db.query("""
                SELECT u.id, u.display_name, r.created_at FROM referral r
                JOIN app_user u ON u.id = r.invitee_id
                WHERE r.inviter_id = ? ORDER BY r.created_at DESC, u.id
                """, (rs, row) -> new Invitee(rs.getObject("id", UUID.class), rs.getString("display_name"),
                rs.getObject("created_at", OffsetDateTime.class)), user);
    }

    private Session newSession(Profile user) {
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(32));
        var expiresAt = OffsetDateTime.now(ZoneOffset.UTC).plusHours(12);
        db.update("INSERT INTO user_session(token_hash, user_id, expires_at) VALUES (?, ?, ?)",
                digest(token), user.id(), expiresAt);
        return new Session(token, expiresAt, user);
    }

    private byte[] randomBytes(int count) {
        byte[] bytes = new byte[count];
        random.nextBytes(bytes);
        return bytes;
    }

    private static String normalize(String email) { return email.strip().toLowerCase(Locale.ROOT); }

    private static String tokenHash(String authorization) {
        if (authorization == null || !authorization.matches("(?i:Bearer) [A-Za-z0-9_-]{43}")) {
            throw ApiError.unauthorized();
        }
        return digest(authorization.substring(7));
    }

    private static String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
