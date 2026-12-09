package io.github.fladx.friends;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.UUID;

final class Models {
    private Models() {}

    record Registration(
            @NotBlank @Email @Size(max = 254) String email,
            @NotBlank @Size(max = 80) String displayName,
            @NotBlank @Size(min = 10, max = 128) String password,
            @Pattern(regexp = "[0-9a-fA-F]{32}") String referralCode) {}
    record Login(@NotBlank @Email @Size(max = 254) String email,
                 @NotBlank @Size(max = 128) String password) {}
    record Profile(UUID id, String displayName) {}
    record Session(String token, OffsetDateTime expiresAt, Profile user) {}
    record ReferralCode(String code) {}
    record Invitee(UUID id, String displayName, OffsetDateTime joinedAt) {}
    record SendRequest(@NotNull UUID recipientId) {}
    enum Status { PENDING, ACCEPTED, REJECTED }
    enum Decision { ACCEPT, REJECT }
    record ResolveRequest(@NotNull Decision decision) {}
    record FriendRequest(UUID id, UUID senderId, String senderName, UUID recipientId, Status status,
                         OffsetDateTime createdAt, OffsetDateTime decidedAt) {}
}
