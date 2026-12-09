#!/usr/bin/env python3
"""Check the real REST API; uses only the Python standard library."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen
from uuid import uuid4

cli = argparse.ArgumentParser(description=__doc__)
cli.add_argument("--base", default="http://127.0.0.1:8081")
mode = cli.add_mutually_exclusive_group()
mode.add_argument("--save-state", type=Path)
mode.add_argument("--check-state", type=Path)
args = cli.parse_args()
base = args.base.rstrip("/") + "/api"


def call(method, route, expected, token=None, payload=None):
    data = json.dumps(payload).encode() if payload is not None else None
    headers = {"Content-Type": "application/json"} if data is not None else {}
    if token:
        headers["Authorization"] = "Bearer " + token
    req = Request(base + route, data=data, headers=headers, method=method)
    try:
        with urlopen(req, timeout=12) as res:
            status, body = res.status, res.read()
    except HTTPError as exc:
        status, body = exc.code, exc.read()
    if status not in ((expected,) if isinstance(expected, int) else expected):
        raise AssertionError(f"{method} {route}: expected {expected}, got {status}: {body[:500]!r}")
    return status, json.loads(body) if body else None


def wait_ready():
    deadline = time.monotonic() + 75
    while True:
        try:
            assert call("GET", "/health", 200)[1] == {"status": "UP"}
            return
        except (URLError, AssertionError, TimeoutError) as exc:
            if time.monotonic() > deadline:
                raise RuntimeError("API did not start") from exc
            time.sleep(1)


def check_persistence(state):
    alice = state["alice"]
    assert call("GET", "/me", 200, alice)[1]["id"] == state["alice_id"]
    assert [b["id"] for b in call("GET", "/referrals/invitees", 200, alice)[1]] == [state["boris_id"]]
    assert [b["id"] for b in call("GET", "/friends", 200, alice)[1]] == [state["vika_id"]]
    print("OK: session, referral history and active friendship persisted")


def main():
    wait_ready()
    if args.check_state:
        check_persistence(json.loads(args.check_state.read_text()))
        return

    prefix = uuid4().hex[:12]
    password = "test-password-only"

    def register(name, email, code=None, expect=201):
        payload = {"displayName": name, "email": email, "password": password}
        if code is not None:
            payload["referralCode"] = code
        return call("POST", "/auth/register", expect, payload=payload)[1]

    def error(code, method, route, status, token=None, payload=None):
        body = call(method, route, status, token, payload)[1]
        assert body.get("code") == code, f"{method} {route}: expected {code}, got {body!r}"

    alice_email = f"alice-{prefix}@example.test"
    boris_email = f"boris-{prefix}@example.test"
    vika_email = f"vika-{prefix}@example.test"
    error("AUTH_REQUIRED", "GET", "/friends", 401)
    error("VALIDATION_FAILED", "POST", "/auth/register", 400, payload={"email": "not-an-email"})
    alice = register("Аня", alice_email)
    at, aid = alice["token"], alice["user"]["id"]
    code = call("GET", "/referrals/code", 200, at)[1]["code"]
    assert call("GET", "/referrals/code", 200, at)[1]["code"] == code
    bad_code = "f" * 32 if code != "f" * 32 else "e" * 32
    assert register("Борис", boris_email, bad_code, 400)["code"] == "INVALID_REFERRAL"
    boris = register("Борис", boris_email, code.upper())
    bt, bid = boris["token"], boris["user"]["id"]
    vika = register("Вика", vika_email)
    vt, vid = vika["token"], vika["user"]["id"]
    assert register("Дубль", boris_email.upper(), expect=409)["code"] == "EMAIL_IN_USE"
    assert call("GET", "/friends", 200, at)[1] == []
    assert [u["id"] for u in call("GET", "/referrals/invitees", 200, at)[1]] == [bid]
    assert call("GET", "/referrals/invitees", 200, vt)[1] == []
    print("OK: registration, invalid and duplicate registrations, separate referral history")

    error("SELF_REQUEST", "POST", "/friend-requests", 400, at, {"recipientId": aid})
    error("USER_NOT_FOUND", "POST", "/friend-requests", 404, at, {"recipientId": str(uuid4())})
    error("INVALID_REQUEST", "POST", "/friend-requests", 400, at, {"recipientId": "invalid"})
    with ThreadPoolExecutor(max_workers=6) as pool:
        responses = list(pool.map(lambda _: call("POST", "/friend-requests", (200, 201), bt,
                                                  {"recipientId": aid}), range(6)))
    assert sum(status == 201 for status, _ in responses) == 1
    rid, = {r["id"] for _, r in responses}
    error("INCOMING_REQUEST_EXISTS", "POST", "/friend-requests", 409, at, {"recipientId": bid})
    route = f"/friend-requests/{rid}/decision"
    error("REQUEST_NOT_FOUND", "PUT", route, 404, bt, {"decision": "ACCEPT"})
    error("REQUEST_NOT_FOUND", "PUT", route, 404, vt, {"decision": "ACCEPT"})
    assert [r["id"] for r in call("GET", "/friend-requests/incoming", 200, at)[1]] == [rid]
    with ThreadPoolExecutor(max_workers=4) as pool:
        decisions = list(pool.map(lambda _: call("PUT", route, 200, at, {"decision": "ACCEPT"}), range(4)))
    assert all(body["status"] == "ACCEPTED" for _, body in decisions)
    error("REQUEST_ALREADY_RESOLVED", "PUT", route, 409, at, {"decision": "REJECT"})
    error("ALREADY_FRIENDS", "POST", "/friend-requests", 409, at, {"recipientId": bid})
    assert call("GET", "/friend-requests/incoming", 200, at)[1] == []
    assert [u["id"] for u in call("GET", "/friends", 200, at)[1]] == [bid]
    assert [u["id"] for u in call("GET", "/friends", 200, bt)[1]] == [aid]
    print("OK: six parallel sends, reciprocal and forbidden actions, four parallel accepts, no duplicates")

    call("DELETE", f"/friends/{bid}", 204, at)
    call("DELETE", f"/friends/{bid}", 204, at)
    assert call("GET", "/friends", 200, bt)[1] == []
    # Repeat the old decision: it is idempotent and must not recreate a removed friendship.
    call("PUT", route, 200, at, {"decision": "ACCEPT"})
    assert call("GET", "/friends", 200, at)[1] == []
    request = call("POST", "/friend-requests", 201, vt, {"recipientId": aid})[1]
    reject = f"/friend-requests/{request['id']}/decision"
    for _ in range(2):
        assert call("PUT", reject, 200, at, {"decision": "REJECT"})[1]["status"] == "REJECTED"
    assert call("GET", "/friend-requests/incoming", 200, at)[1] == []
    assert call("GET", "/friends", 200, at)[1] == []
    # Create a second friendship to prove current links also survive a restart.
    request = call("POST", "/friend-requests", 201, vt, {"recipientId": aid})[1]
    call("PUT", f"/friend-requests/{request['id']}/decision", 200, at, {"decision": "ACCEPT"})
    alt = call("POST", "/auth/login", 200, payload={"email": alice_email, "password": password})[1]["token"]
    error("AUTH_REQUIRED", "POST", "/auth/login", 401, payload={"email": alice_email, "password": "incorrect"})
    call("DELETE", "/auth/session", 204, alt)
    error("AUTH_REQUIRED", "GET", "/me", 401, alt)
    state = {"alice": at, "alice_id": aid, "boris_id": bid, "vika_id": vid}
    check_persistence(state)
    if args.save_state:
        # Temporary local demo credentials, not repository artifacts.
        with open(args.save_state, "x", encoding="utf-8", opener=_private_file) as state_file:
            json.dump(state, state_file)
    print("OK: rejection, repeated deletion, retained referral, login and token revocation")


def _private_file(path, flags):
    import os
    return os.open(path, flags, 0o600)


if __name__ == "__main__":
    main()
