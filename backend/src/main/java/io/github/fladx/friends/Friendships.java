package io.github.fladx.friends;

import static io.github.fladx.friends.Database.*;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

final class Friendships {
    record Request(UUID id, UUID senderId, UUID recipientId, String status) {}
    record IncomingRequest(UUID id, UUID senderId, UUID recipientId, String status, String senderLogin) {}

    enum Decision {
        ACCEPT("accepted"), REJECT("rejected");

        private final String status;

        Decision(String status) {
            this.status = status;
        }
    }

    private static final String REQUEST = "SELECT id, sender_id, recipient_id, status FROM friend_request ";

    Request send(Connection connection, UUID sender, UUID recipient) throws SQLException {
        if (sender.equals(recipient)) throw ApiFailure.bad("SELF_REQUEST", "Нельзя отправить заявку самому себе.");
        if (!lockPair(connection, sender, recipient)) {
            throw ApiFailure.missing("USER_NOT_FOUND", "Получатель не найден.");
        }
        if (first(connection, """
                SELECT 1 FROM friendship WHERE user_low = least(?::uuid, ?::uuid)
                    AND user_high = greatest(?::uuid, ?::uuid)
                """, row -> row.getInt(1), sender, recipient, sender, recipient).isPresent()) {
            throw ApiFailure.conflict("ALREADY_FRIENDS", "Вы уже друзья.");
        }
        var pending = first(connection, REQUEST + """
                WHERE pair_low = least(?::uuid, ?::uuid) AND pair_high = greatest(?::uuid, ?::uuid)
                    AND status = 'pending'
                """, Friendships::request, sender, recipient, sender, recipient);
        if (pending.isPresent()) {
            if (pending.get().senderId.equals(sender)) return pending.get();
            throw ApiFailure.conflict("RECIPROCAL_REQUEST", "Уже есть встречная заявка.");
        }
        var id = UUID.randomUUID();
        update(connection, "INSERT INTO friend_request(id, sender_id, recipient_id) VALUES (?, ?, ?)", id, sender, recipient);
        return new Request(id, sender, recipient, "pending");
    }

    List<Request> incoming(Connection connection, UUID owner) throws SQLException {
        return select(connection, REQUEST + "WHERE recipient_id = ? AND status = 'pending' ORDER BY created_at, id",
                Friendships::request, owner);
    }

    List<IncomingRequest> incomingWithSender(Connection connection, UUID owner) throws SQLException {
        return select(connection, """
                SELECT r.id, r.sender_id, r.recipient_id, r.status, u.login AS sender_login
                FROM friend_request r JOIN app_user u ON u.id = r.sender_id
                WHERE r.recipient_id = ? AND r.status = 'pending' ORDER BY r.created_at, r.id
                """, row -> new IncomingRequest(row.getObject("id", UUID.class),
                row.getObject("sender_id", UUID.class), row.getObject("recipient_id", UUID.class),
                row.getString("status"), row.getString("sender_login")), owner);
    }

    Request decide(Connection connection, UUID owner, UUID requestId, Decision decision) throws SQLException {
        var before = find(connection, requestId);
        if (!owner.equals(before.recipientId)) throw ApiFailure.forbidden();
        lockPair(connection, before.senderId, before.recipientId);
        var current = find(connection, requestId);
        if (current.status.equals(decision.status)) return current;
        if (!current.status.equals("pending")) {
            throw ApiFailure.conflict("REQUEST_ALREADY_RESOLVED", "По заявке уже принято другое решение.");
        }
        update(connection, "UPDATE friend_request SET status = ?, decided_at = now() WHERE id = ?",
                decision.status, requestId);
        if (decision == Decision.ACCEPT) {
            update(connection, """
                    INSERT INTO friendship(user_low, user_high)
                    VALUES (least(?::uuid, ?::uuid), greatest(?::uuid, ?::uuid))
                    """, current.senderId, owner, current.senderId, owner);
        }
        return new Request(requestId, current.senderId, owner, decision.status);
    }

    List<Accounts.Summary> list(Connection connection, UUID owner) throws SQLException {
        return select(connection, """
                SELECT u.id, u.login FROM (
                    SELECT user_high AS friend_id FROM friendship WHERE user_low = ?
                    UNION ALL
                    SELECT user_low AS friend_id FROM friendship WHERE user_high = ?
                ) f JOIN app_user u ON u.id = f.friend_id
                ORDER BY u.login, u.id
                """, Accounts::summary, owner, owner);
    }

    void remove(Connection connection, UUID owner, UUID other) throws SQLException {
        if (owner.equals(other) || !lockPair(connection, owner, other)) return;
        update(connection, """
                DELETE FROM friendship WHERE user_low = least(?::uuid, ?::uuid)
                    AND user_high = greatest(?::uuid, ?::uuid)
                """, owner, other, owner, other);
    }

    private static Request find(Connection connection, UUID id) throws SQLException {
        return first(connection, REQUEST + "WHERE id = ?", Friendships::request, id)
                .orElseThrow(() -> ApiFailure.missing("REQUEST_NOT_FOUND", "Заявка не найдена."));
    }

    private static Request request(ResultSet row) throws SQLException {
        return new Request(row.getObject("id", UUID.class), row.getObject("sender_id", UUID.class),
                row.getObject("recipient_id", UUID.class), row.getString("status"));
    }

    private static boolean lockPair(Connection connection, UUID left, UUID right) throws SQLException {
        // All mutations lock the same two rows in PostgreSQL UUID order, including reciprocal sends.
        return select(connection, "SELECT id FROM app_user WHERE id IN (?, ?) ORDER BY id FOR UPDATE",
                row -> row.getObject(1, UUID.class), left, right).size() == 2;
    }
}
