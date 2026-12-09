package io.github.fladx.friends;

import static io.github.fladx.friends.Database.*;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

final class Referrals {
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    private final SecureRandom random = new SecureRandom();

    record Registration(UUID id, String login, String referralCode, UUID inviterId) {}
    record Code(String code) {}
    record User(UUID id, String login) {}
    record Invitees(List<User> invitees, int total) {}

    Registration register(Connection connection, String login, String incomingCode) throws SQLException {
        if (loginTaken(connection, login)) throw loginConflict();
        UUID inviter = null;
        if (incomingCode != null) {
            if (!incomingCode.matches("[A-Z0-9]{8}")) throw invalidCode();
            inviter = first(connection, "SELECT id FROM app_user WHERE referral_code = ?",
                    row -> row.getObject("id", UUID.class), incomingCode).orElseThrow(Referrals::invalidCode);
        }

        // ON CONFLICT keeps the PostgreSQL transaction usable after a random code collision.
        for (int attempt = 0; attempt < 16; attempt++) {
            UUID id = UUID.randomUUID();
            String code = randomCode();
            int inserted = update(connection, """
                    INSERT INTO app_user(id, login, referral_code) VALUES (?, ?, ?)
                    ON CONFLICT DO NOTHING
                    """, id, login, code);
            if (inserted == 1) {
                if (inviter != null) update(connection,
                        "INSERT INTO referral(invitee_id, inviter_id) VALUES (?, ?)", id, inviter);
                return new Registration(id, login, code, inviter);
            }
            if (loginTaken(connection, login)) throw loginConflict();
        }
        throw new IllegalStateException("Could not allocate a unique referral code");
    }

    void requireUser(Connection connection, UUID id) throws SQLException {
        if (first(connection, "SELECT id FROM app_user WHERE id = ?", row -> row.getObject("id", UUID.class), id).isEmpty()) {
            throw ApiFailure.unauthenticated();
        }
    }

    Code code(Connection connection, UUID id) throws SQLException {
        return new Code(first(connection, "SELECT referral_code FROM app_user WHERE id = ?",
                row -> row.getString(1), id).orElseThrow(ApiFailure::unauthenticated));
    }

    Invitees invitees(Connection connection, UUID inviter) throws SQLException {
        var users = select(connection, """
                SELECT u.id, u.login FROM referral r JOIN app_user u ON u.id = r.invitee_id
                WHERE r.inviter_id = ? ORDER BY r.created_at, u.id
                """, row -> new User(row.getObject("id", UUID.class), row.getString("login")), inviter);
        return new Invitees(users, users.size());
    }

    User findUser(Connection connection, String login) throws SQLException {
        return first(connection, "SELECT id, login FROM app_user WHERE login = ?",
                row -> new User(row.getObject("id", UUID.class), row.getString("login")), login)
                .orElseThrow(() -> ApiFailure.missing("USER_NOT_FOUND", "Пользователь не найден."));
    }

    private static boolean loginTaken(Connection connection, String login) throws SQLException {
        return first(connection, "SELECT 1 FROM app_user WHERE login = ?", row -> row.getInt(1), login).isPresent();
    }

    private String randomCode() {
        char[] result = new char[8];
        for (int i = 0; i < result.length; i++) result[i] = ALPHABET.charAt(random.nextInt(ALPHABET.length()));
        return new String(result);
    }

    private static ApiFailure loginConflict() {
        return ApiFailure.conflict("LOGIN_IN_USE", "Этот логин уже зарегистрирован.");
    }
    private static ApiFailure invalidCode() {
        return ApiFailure.bad("INVALID_REFERRAL", "Код приглашения неверный или не существует.");
    }
}
