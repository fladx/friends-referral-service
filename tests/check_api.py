#!/usr/bin/env python3
"""The 13 numbered Skillfactory acceptance cases, plus a separate concurrency bonus."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import re
import threading
import time
from urllib.error import HTTPError, URLError
from urllib.parse import quote
from urllib.request import Request, urlopen
from uuid import uuid4

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--base", default="http://127.0.0.1:8080")
mode = parser.add_mutually_exclusive_group(required=True)
mode.add_argument("--save-state", type=Path, help="Run cases 1–12, prepare case 13, save synthetic IDs")
mode.add_argument("--check-state", type=Path, help="Finish case 13 after restarting the stack")
args = parser.parse_args()
base = args.base.rstrip("/") + "/api"


def call(method, route, expected, who=None, body=None):
    data = None if body is None else json.dumps(body).encode()
    headers = {"Content-Type": "application/json"} if data is not None else {}
    if who is not None:
        headers["X-User-Id"] = who
    req = Request(base + route, data=data, headers=headers, method=method)
    try:
        with urlopen(req, timeout=10) as res:
            status, payload = res.status, res.read()
    except HTTPError as exc:
        status, payload = exc.code, exc.read()
    allowed = (expected,) if isinstance(expected, int) else expected
    assert status in allowed, f"{method} {route}: expected {expected}, got {status}: {payload[:800]!r}"
    if status == 204:
        assert not payload, f"{method} {route}: 204 must not have a body"
    return status, json.loads(payload) if payload else None


def check_error(code, expected, method, route, who=None, body=None):
    data = call(method, route, expected, who, body)[1]
    assert data.get("code") == code and data.get("message"), data


def register(login, code=None):
    data = {"login": login}
    if code is not None:
        data["referralCode"] = code
    result = call("POST", "/users", 200, body=data)[1]
    assert re.fullmatch(r"[A-Z0-9]{8}", result["referralCode"]), result
    assert result["login"] == login
    return result


def launch_request(sender, recipient):
    return call("POST", "/friend-requests", 200, sender, {"recipientId": recipient})[1]


def resolve(recipient, request_id, decision):
    return call("PUT", f"/friend-requests/{request_id}/decision", 200, recipient, {"decision": decision})[1]


def listing(user, route="/friends"):
    return call("GET", route, 200, user)[1]


def wait_ready():
    until = time.monotonic() + 60
    while True:
        try:
            assert call("GET", "/health", 200)[1] == {"status": "UP"}
            return
        except (URLError, AssertionError, TimeoutError, ConnectionError) as error:
            if time.monotonic() > until:
                raise RuntimeError("API did not start") from error
            time.sleep(1)


def initial():
    prefix = uuid4().hex[:12]
    name = lambda n: f"case-{prefix}-user{n}"
    people = [register(name(n)) for n in range(1, 6)]
    u1, u2, u3, u4, u5 = [u["id"] for u in people]
    c1 = people[0]["referralCode"]

    for nobody in (None, "invalid", str(uuid4())):
        check_error("UNRECOGNIZED_USER", 401, "GET", "/friends", nobody)
        check_error("UNRECOGNIZED_USER", 401, "POST", "/friend-requests", nobody, [])
        check_error("UNRECOGNIZED_USER", 401, "PUT", f"/friend-requests/{uuid4()}/decision", nobody, [])
    check_error("INVALID_JSON", 400, "POST", "/friend-requests", u1, [])
    check_error("INVALID_JSON", 400, "PUT", f"/friend-requests/{uuid4()}/decision", u1, [])

    assert listing(u1, "/referrals/code") == listing(u1, "/referrals/code") == {"code": c1}
    print("01 PASS: постоянный код возвращается повторно")

    u6_data = register(name(6), c1)
    u6 = u6_data["id"]
    assert u6_data["inviterId"] == u1 and u6_data["referralCode"] != c1
    assert listing(u1) == listing(u6) == []
    assert listing(u1, "/referrals/invitees") == {"invitees": [{"id": u6, "login": name(6)}], "total": 1}
    print("02 PASS: регистрация по коду, связь записана, дружбы нет")

    unknown = "ZZZZ9999" if c1 != "ZZZZ9999" else "ZZZZ9998"
    check_error("INVALID_REFERRAL", 400, "POST", "/users", body={"login": name(7), "referralCode": unknown})
    assert listing(u1, "/referrals/invitees")["total"] == 1
    assert register(name(7))["inviterId"] is None
    print("03 PASS: неверный код не оставляет пользователя или приглашение")

    check_error("SELF_REQUEST", 400, "POST", "/friend-requests", u2, {"recipientId": u2})
    check_error("USER_NOT_FOUND", 404, "POST", "/friend-requests", u2, {"recipientId": str(uuid4())})
    req = launch_request(u2, u3)
    assert req["id"] and req["status"] == "pending" and listing(u2) == listing(u3) == []
    print("04 PASS: заявка ожидает решения, дружбы ещё нет")

    assert listing(u3, "/friend-requests/incoming") == [req]
    assert listing(u2, "/friend-requests/incoming") == []
    print("05 PASS: заявку видит только её получатель")

    assert resolve(u3, req["id"], "accept")["status"] == "accepted"
    assert listing(u2) == [{"id": u3, "login": name(3)}]
    assert listing(u3) == [{"id": u2, "login": name(2)}]
    assert listing(u3, "/friend-requests/incoming") == []
    check_error("ALREADY_FRIENDS", 409, "POST", "/friend-requests", u3, {"recipientId": u2})
    print("06 PASS: принятие создаёт одну двустороннюю связь")

    call("DELETE", f"/friends/{u2}", 204, u3)
    rejected = launch_request(u2, u3)
    assert resolve(u3, rejected["id"], "reject")["status"] == "rejected"
    assert resolve(u3, rejected["id"], "reject")["status"] == "rejected"
    assert listing(u2) == listing(u3) == []
    next_req = launch_request(u2, u3)
    assert next_req["id"] != rejected["id"]
    print("07 PASS: отказ не создаёт дружбу и допускает новую заявку")

    decision_path = f"/friend-requests/{next_req['id']}/decision"
    for stranger in (u2, u4):
        check_error("FORBIDDEN", 403, "PUT", decision_path, stranger, {"decision": "accept"})
    check_error("RECIPROCAL_REQUEST", 409, "POST", "/friend-requests", u3, {"recipientId": u2})
    assert listing(u3, "/friend-requests/incoming") == [next_req]
    print("08 PASS: чужое решение 403, встречная заявка 409")

    resolve(u3, next_req["id"], "accept")
    for _ in range(2):
        assert listing(u2) == [{"id": u3, "login": name(3)}]
        assert listing(u3) == [{"id": u2, "login": name(2)}]
    print("09 PASS: список друзей возвращает ID и логины")

    fresh = register(name(8))
    assert fresh["id"] and fresh["inviterId"] is None
    check_error("LOGIN_IN_USE", 409, "POST", "/users", body={"login": name(8)})
    check_error("LOGIN_IN_USE", 409, "POST", "/users", body={"login": name(8), "referralCode": fresh["referralCode"]})
    print("10 PASS: регистрация без кода и конфликт повторного логина")

    unicode_login = prefix + "я🌱" * ((80 - len(prefix)) // 2)
    assert len(unicode_login) == 80
    assert register(unicode_login)["login"] == unicode_login
    check_error("INVALID_LOGIN", 400, "POST", "/users", body={"login": unicode_login + "🌱"})

    lookup_login = prefix + " + & = Виктор"
    lookup_user = register(lookup_login)
    lookup = "/users?login=" + quote(lookup_login)
    assert call("GET", lookup, 200, u1)[1] == {"id": lookup_user["id"], "login": lookup_login}
    check_error("UNRECOGNIZED_USER", 401, "GET", lookup)
    check_error("USER_NOT_FOUND", 404, "GET", "/users?login=" + quote(prefix + "-missing"), u1)

    assert listing(u1, "/referrals/invitees") == {"invitees": [{"id": u6, "login": name(6)}], "total": 1}
    assert listing(u2, "/referrals/invitees") == {"invitees": [], "total": 0}
    print("11 PASS: свой список приглашённых содержит логины и число записей")

    referral_request = launch_request(u6, u1)
    assert resolve(u1, referral_request["id"], "accept")["status"] == "accepted"
    for _ in range(2):
        call("DELETE", f"/friends/{u1}", 204, u6)
    assert listing(u6) == listing(u1) == []
    assert resolve(u1, referral_request["id"], "accept")["status"] == "accepted"
    assert listing(u6) == listing(u1) == []
    assert listing(u1, "/referrals/invitees")["total"] == 1
    print("12 PASS: повторное удаление не стирает рефералку; старое принятие не восстанавливает дружбу")

    pending = launch_request(u4, u5)
    assert launch_request(u4, u5) == pending
    assert resolve(u3, next_req["id"], "accept")["status"] == "accepted"
    assert len(listing(u3)) == 1
    check_error("REQUEST_ALREADY_RESOLVED", 409, "PUT", decision_path, u3, {"decision": "reject"})

    # Both directions start together. Then four clients decide the same request at once.
    gate = threading.Barrier(2)
    def reciprocal(pair):
        gate.wait(timeout=5)
        return call("POST", "/friend-requests", (200, 409), pair[0], {"recipientId": pair[1]})
    with ThreadPoolExecutor(4) as threads:
        raced = list(threads.map(reciprocal, [(u1, u2), (u2, u1)]))
        assert sorted(status for status, _ in raced) == [200, 409]
        winner = next(body for status, body in raced if status == 200)
        recipient, sender = winner["recipientId"], winner["senderId"]
        assert listing(recipient, "/friend-requests/incoming") == [winner]
        assert listing(sender, "/friend-requests/incoming") == []
        gate = threading.Barrier(4)
        def accept(_):
            gate.wait(timeout=5)
            return resolve(recipient, winner["id"], "accept")
        assert all(obj["status"] == "accepted" for obj in threads.map(accept, range(4)))
        assert [x["id"] for x in listing(u1)] == [u2]
        assert {x["id"] for x in listing(u2)} == {u1, u3}
    print("EXTRA PASS: одновременные встречные заявки и четыре параллельных принятия")

    args.save_state.write_text(json.dumps({
        "u1": u1, "u2": u2, "u3": u3, "u5": u5, "u6": u6,
        "login6": name(6), "referralCode": c1, "pending": pending,
        "closed": rejected, "accepted": next_req
    }), encoding="utf-8")
    print("13 PREPARED: перезапустите сервис и БД, затем вызовите --check-state")


def after_restart():
    state = json.loads(args.check_state.read_text(encoding="utf-8"))
    assert listing(state["u1"], "/referrals/code") == {"code": state["referralCode"]}
    assert listing(state["u1"], "/referrals/invitees") == {
        "invitees": [{"id": state["u6"], "login": state["login6"]}], "total": 1,
    }
    assert listing(state["u5"], "/friend-requests/incoming") == [state["pending"]]
    assert listing(state["u3"], "/friend-requests/incoming") == []
    assert [friend["id"] for friend in listing(state["u3"])] == [state["u2"]]
    assert state["u3"] in {friend["id"] for friend in listing(state["u2"])}
    for key, opposite in (("closed", "accept"), ("accepted", "reject")):
        path = f"/friend-requests/{state[key]['id']}/decision"
        check_error("REQUEST_ALREADY_RESOLVED", 409, "PUT", path, state["u3"], {"decision": opposite})
    assert resolve(state["u3"], state["closed"]["id"], "reject")["status"] == "rejected"
    assert resolve(state["u3"], state["accepted"]["id"], "accept")["status"] == "accepted"
    print("13 PASS: после перезапуска сохранились пользователи, коды, открытая и закрытые заявки, рефералка и дружба")


wait_ready()
after_restart() if args.check_state else initial()
