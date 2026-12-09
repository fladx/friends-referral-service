package io.github.fladx.friends;

import static io.github.fladx.friends.Models.*;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
class FriendsApi {
    private final Accounts accounts;
    private final Friendships friendships;
    private final JdbcTemplate db;

    FriendsApi(Accounts accounts, Friendships friendships, JdbcTemplate db) {
        this.accounts = accounts;
        this.friendships = friendships;
        this.db = db;
    }

    @GetMapping("/health")
    Map<String, String> health() {
        db.queryForObject("SELECT 1", Integer.class);
        return Map.of("status", "UP");
    }

    @PostMapping("/auth/register")
    ResponseEntity<Session> register(@Valid @RequestBody Registration input) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(accounts.register(input));
    }

    @PostMapping("/auth/login")
    ResponseEntity<Session> login(@Valid @RequestBody Login input) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(accounts.login(input));
    }

    @DeleteMapping("/auth/session")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest request) { accounts.logout(request.getHeader(HttpHeaders.AUTHORIZATION)); }

    @GetMapping("/me")
    Profile profile(HttpServletRequest request) { return actor(request); }

    @GetMapping("/referrals/code")
    ReferralCode code(HttpServletRequest request) { return accounts.code(actor(request).id()); }

    @GetMapping("/referrals/invitees")
    List<Invitee> referrals(HttpServletRequest request) { return accounts.referrals(actor(request).id()); }

    @PostMapping("/friend-requests")
    ResponseEntity<FriendRequest> send(HttpServletRequest request, @Valid @RequestBody SendRequest input) {
        var result = friendships.send(actor(request).id(), input.recipientId());
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.request());
    }

    @GetMapping("/friend-requests/incoming")
    List<FriendRequest> incoming(HttpServletRequest request) { return friendships.incoming(actor(request).id()); }

    @PutMapping("/friend-requests/{id}/decision")
    FriendRequest decide(HttpServletRequest request, @PathVariable UUID id, @Valid @RequestBody ResolveRequest input) {
        return friendships.resolve(actor(request).id(), id, input.decision());
    }

    @GetMapping("/friends")
    List<Profile> friends(HttpServletRequest request) { return friendships.list(actor(request).id()); }

    @DeleteMapping("/friends/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(HttpServletRequest request, @PathVariable UUID id) { friendships.remove(actor(request).id(), id); }

    private Profile actor(HttpServletRequest request) { return accounts.authenticate(request.getHeader(HttpHeaders.AUTHORIZATION)); }
}
