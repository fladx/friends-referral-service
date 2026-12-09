package io.github.fladx.friends;

import static io.github.fladx.friends.Models.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class Friendships {
    private static final String REQUEST_VIEW = """
            SELECT r.id, r.sender_id, u.display_name AS sender_name, r.recipient_id, r.status, r.created_at, r.decided_at
            FROM friend_request r JOIN app_user u ON u.id = r.sender_id
            """;

    private final JdbcTemplate db;
    Friendships(JdbcTemplate db) { this.db = db; }

    record Sent(FriendRequest request, boolean created) {}

    @Transactional
    public Sent send(UUID sender, UUID recipient) {
        if (sender.equals(recipient)) {
            throw new ApiError(HttpStatus.BAD_REQUEST, "SELF_REQUEST", "Нельзя отправить заявку самому себе.");
        }
        lockPair(sender, recipient);
        if (Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM friendship WHERE user_low = least(?::uuid, ?::uuid)
                    AND user_high = greatest(?::uuid, ?::uuid))
                """, Boolean.class, sender, recipient, sender, recipient))) {
            throw conflict("ALREADY_FRIENDS", "Вы уже друзья.");
        }
        var pending = db.query(REQUEST_VIEW + """
                WHERE r.pair_low = least(?::uuid, ?::uuid) AND r.pair_high = greatest(?::uuid, ?::uuid)
                  AND r.status = 'PENDING'
                """, this::mapRequest, sender, recipient, sender, recipient).stream().findFirst();
        if (pending.isPresent()) {
            if (pending.get().senderId().equals(sender)) return new Sent(pending.get(), false);
            throw conflict("INCOMING_REQUEST_EXISTS", "От этого пользователя уже есть входящая заявка.");
        }
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO friend_request(id, sender_id, recipient_id) VALUES (?, ?, ?)", id, sender, recipient);
        return new Sent(find(id).orElseThrow(), true);
    }

    List<FriendRequest> incoming(UUID recipient) {
        return db.query(REQUEST_VIEW + """
                WHERE r.recipient_id = ? AND r.status = 'PENDING' ORDER BY r.created_at DESC, r.id
                """, this::mapRequest, recipient);
    }

    @Transactional
    public FriendRequest resolve(UUID recipient, UUID requestId, Decision decision) {
        var before = find(requestId).filter(r -> r.recipientId().equals(recipient)).orElseThrow(this::requestMissing);
        lockPair(before.senderId(), before.recipientId());
        var request = find(requestId).orElseThrow(this::requestMissing);
        var target = decision == Decision.ACCEPT ? Status.ACCEPTED : Status.REJECTED;
        if (request.status() == target) return request;
        if (request.status() != Status.PENDING) {
            throw conflict("REQUEST_ALREADY_RESOLVED", "По этой заявке уже принято другое решение.");
        }
        db.update("UPDATE friend_request SET status = ?, decided_at = now() WHERE id = ?", target.name(), requestId);
        if (target == Status.ACCEPTED) {
            db.update("""
                    INSERT INTO friendship(user_low, user_high)
                    VALUES (least(?::uuid, ?::uuid), greatest(?::uuid, ?::uuid))
                    """, request.senderId(), recipient, request.senderId(), recipient);
        }
        return find(requestId).orElseThrow();
    }

    List<Profile> list(UUID user) {
        return db.query("""
                SELECT u.id, u.display_name FROM (
                    SELECT user_high AS friend_id FROM friendship WHERE user_low = ?
                    UNION ALL
                    SELECT user_low AS friend_id FROM friendship WHERE user_high = ?
                ) f JOIN app_user u ON u.id = f.friend_id
                ORDER BY u.display_name, u.id
                """, (rs, row) -> new Profile(rs.getObject("id", UUID.class), rs.getString("display_name")), user, user);
    }

    @Transactional
    public void remove(UUID user, UUID friend) {
        if (user.equals(friend)) return;
        // A missing relationship is already deleted. Lock existing users in the same order as send/resolve.
        if (!tryLockPair(user, friend)) return;
        db.update("""
                DELETE FROM friendship WHERE user_low = least(?::uuid, ?::uuid)
                    AND user_high = greatest(?::uuid, ?::uuid)
                """, user, friend, user, friend);
    }

    private Optional<FriendRequest> find(UUID id) {
        return db.query(REQUEST_VIEW + "WHERE r.id = ?", this::mapRequest, id).stream().findFirst();
    }

    private FriendRequest mapRequest(ResultSet rs, int row) throws SQLException {
        return new FriendRequest(rs.getObject("id", UUID.class), rs.getObject("sender_id", UUID.class),
                rs.getString("sender_name"), rs.getObject("recipient_id", UUID.class),
                Status.valueOf(rs.getString("status")), rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("decided_at", OffsetDateTime.class));
    }

    private boolean tryLockPair(UUID first, UUID second) {
        // Canonical database ordering avoids inverted lock acquisition for simultaneous reciprocal requests.
        return db.queryForList("SELECT id FROM app_user WHERE id IN (?, ?) ORDER BY id FOR UPDATE",
                UUID.class, first, second).size() == 2;
    }

    private void lockPair(UUID first, UUID second) {
        if (!tryLockPair(first, second)) throw new ApiError(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "Пользователь не найден.");
    }

    private ApiError requestMissing() {
        return new ApiError(HttpStatus.NOT_FOUND, "REQUEST_NOT_FOUND", "Заявка не найдена.");
    }

    private static ApiError conflict(String code, String message) {
        return new ApiError(HttpStatus.CONFLICT, code, message);
    }
}
