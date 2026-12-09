CREATE TABLE app_user (
    id uuid PRIMARY KEY,
    email varchar(254) NOT NULL UNIQUE CHECK (email = lower(email)),
    display_name varchar(80) NOT NULL CHECK (length(trim(display_name)) > 0),
    password_hash text NOT NULL,
    referral_code varchar(32) NOT NULL UNIQUE,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE user_session (
    token_hash char(64) PRIMARY KEY,
    user_id uuid NOT NULL REFERENCES app_user(id),
    expires_at timestamptz NOT NULL
);
CREATE INDEX session_expiry_idx ON user_session(expires_at);
CREATE INDEX session_user_idx ON user_session(user_id);

CREATE TABLE referral (
    invitee_id uuid PRIMARY KEY REFERENCES app_user(id),
    inviter_id uuid NOT NULL REFERENCES app_user(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK (inviter_id <> invitee_id)
);
CREATE INDEX referral_inviter_idx ON referral(inviter_id, created_at DESC, invitee_id);

CREATE TABLE friend_request (
    id uuid PRIMARY KEY,
    sender_id uuid NOT NULL REFERENCES app_user(id),
    recipient_id uuid NOT NULL REFERENCES app_user(id),
    pair_low uuid GENERATED ALWAYS AS (least(sender_id, recipient_id)) STORED,
    pair_high uuid GENERATED ALWAYS AS (greatest(sender_id, recipient_id)) STORED,
    status varchar(8) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','ACCEPTED','REJECTED')),
    created_at timestamptz NOT NULL DEFAULT now(),
    decided_at timestamptz,
    CHECK (sender_id <> recipient_id),
    CHECK ((status = 'PENDING') = (decided_at IS NULL))
);
CREATE UNIQUE INDEX one_pending_request_per_pair ON friend_request(pair_low, pair_high) WHERE status = 'PENDING';
CREATE INDEX friend_inbox_idx ON friend_request(recipient_id, created_at DESC, id) WHERE status = 'PENDING';

CREATE TABLE friendship (
    user_low uuid NOT NULL REFERENCES app_user(id),
    user_high uuid NOT NULL REFERENCES app_user(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (user_low, user_high),
    CHECK (user_low < user_high)
);
CREATE INDEX friendship_reverse_idx ON friendship(user_high, user_low);
