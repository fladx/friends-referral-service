package io.github.fladx.friends;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

final class Accounts {
    record Summary(UUID id, String login) {}

    private Accounts() {}

    static void requireExisting(Connection connection, UUID id) throws SQLException {
        if (Database.first(connection, "SELECT 1 FROM app_user WHERE id = ?", row -> row.getInt(1), id).isEmpty()) {
            throw ApiFailure.unauthenticated();
        }
    }

    static Summary byLogin(Connection connection, String login) throws SQLException {
        return Database.first(connection, "SELECT id, login FROM app_user WHERE login = ?", Accounts::summary, login)
                .orElseThrow(() -> ApiFailure.missing("USER_NOT_FOUND", "Пользователь не найден."));
    }

    static Summary summary(ResultSet row) throws SQLException {
        return new Summary(row.getObject("id", UUID.class), row.getString("login"));
    }
}
