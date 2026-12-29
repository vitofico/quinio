import pytest
from fastapi import HTTPException

from quinio_server.core.login_guard import LoginGuard


def _refused(guard, ip):
    with pytest.raises(HTTPException) as refused:
        guard.begin(ip)
    assert (refused.value.status_code, refused.value.detail) == (429, "login_rate_limited")
    assert refused.value.headers is not None
    return refused.value.headers["Retry-After"]


def _attempt(guard, ip):
    guard.begin(ip)
    guard.inflight -= 1


def test_too_many_attempts_say_when_the_minute_is_over():
    now = 1000
    guard = LoginGuard(clock=lambda: now)
    for _ in range(8):
        _attempt(guard, "a")
    now = 1020
    assert _refused(guard, "a") == "40"
    _attempt(guard, "b")
    now = 1060
    _attempt(guard, "a")


def test_the_limit_of_the_whole_server_says_the_same():
    now = 1000
    guard = LoginGuard(clock=lambda: now)
    for n in range(30):
        _attempt(guard, f"address-{n}")
    now = 1050
    assert _refused(guard, "another") == "10"


def test_two_sign_ins_at_once_ask_the_third_to_wait_a_second():
    guard = LoginGuard(clock=lambda: 1000)
    guard.begin("a")
    guard.begin("b")
    assert _refused(guard, "c") == "1"
