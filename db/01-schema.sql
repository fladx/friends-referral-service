BEGIN;

CREATE TABLE app_user (
    id uuid PRIMARY KEY,
    login varchar(80) NOT NULL UNIQUE,
    referral_code varchar(8) NOT NULL UNIQUE CHECK (referral_code ~ '^[A-Z0-9]{8}$')
);

CREATE TABLE referral (
    invitee_id uuid PRIMARY KEY REFERENCES app_user(id),
    inviter_id uuid NOT NULL REFERENCES app_user(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK (inviter_id <> invitee_id)
);
CREATE INDEX referral_inviter_idx ON referral(inviter_id, created_at, invitee_id);

CREATE TABLE friend_request (
    id uuid PRIMARY KEY,
    sender_id uuid NOT NULL REFERENCES app_user(id),
    recipient_id uuid NOT NULL REFERENCES app_user(id),
    pair_low uuid GENERATED ALWAYS AS (least(sender_id, recipient_id)) STORED,
    pair_high uuid GENERATED ALWAYS AS (greatest(sender_id, recipient_id)) STORED,
    status varchar(8) NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','accepted','rejected')),
    created_at timestamptz NOT NULL DEFAULT now(),
    decided_at timestamptz,
    CHECK (sender_id <> recipient_id),
    CHECK ((status = 'pending') = (decided_at IS NULL))
);
CREATE UNIQUE INDEX one_open_request_per_pair ON friend_request(pair_low, pair_high) WHERE status = 'pending';
CREATE INDEX friend_inbox_idx ON friend_request(recipient_id, created_at, id) WHERE status = 'pending';

CREATE TABLE friendship (
    user_low uuid NOT NULL REFERENCES app_user(id),
    user_high uuid NOT NULL REFERENCES app_user(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (user_low, user_high),
    CHECK (user_low < user_high)
);
CREATE INDEX friendship_reverse_idx ON friendship(user_high, user_low);
COMMIT;
