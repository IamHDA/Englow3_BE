"""scripts/admin_login.py: signing in to Supabase from the terminal for the admin loaders, offline.

`urllib.request.urlopen` is replaced by a pretend Supabase (supabase_fake.py), and `input` and `getpass.getpass` by
canned answers, so the real request code runs but nothing leaves the machine and nothing is typed. The rules kept
here: which Supabase project and key are used and in what order they are looked up, a wrong password is asked for
again and then given up on, the token is renewed before it runs out, and neither the password nor a token ever
reaches the screen, an exception or a traceback."""

from __future__ import annotations

import argparse
import base64
import getpass
import io
import json
import sys
import traceback
import urllib.error
import urllib.request
from pathlib import Path

import pytest
from supabase_fake import EMAIL, KEY, PASSWORD, SUPABASE, FakeSupabase, Terminal, refusal

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "scripts"))
import admin_api  # noqa: E402
import admin_login  # noqa: E402

BASE = "https://api.test"
ISSUER = "https://abc.supabase.co/auth/v1"
ENV_NAMES = ["ENGLOW_TOKEN", "SUPABASE_URL", "SUPABASE_ISSUER_URI", "SUPABASE_PUBLISHABLE_KEY", "SUPABASE_ANON_KEY",
             "NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY"]


@pytest.fixture(autouse=True)
def isolated(monkeypatch, tmp_path):
    """No Supabase or token setting from the machine running the tests, and no real .env."""
    for name in ENV_NAMES:
        monkeypatch.delenv(name, raising=False)
    monkeypatch.setattr(admin_login, "ENV_FILE", tmp_path / "missing.env")


@pytest.fixture
def supabase(monkeypatch):
    fake = FakeSupabase()
    monkeypatch.setattr(urllib.request, "urlopen", fake)
    return fake


def env_file(tmp_path, monkeypatch, text):
    path = tmp_path / ".env"
    path.write_text(text, encoding="utf-8")
    monkeypatch.setattr(admin_login, "ENV_FILE", path)
    return path


class Clock:
    def __init__(self):
        self.now = 1000.0

    def __call__(self):
        return self.now


# --- .env and the Supabase address ------------------------------------------------------------------------


def test_env_file_reads_simple_lines_and_ignores_the_rest(tmp_path):
    path = tmp_path / ".env"
    path.write_text(
        "# a comment\n\nPLAIN=value\nSPACED = padded \nDOUBLE=\"quoted value\"\nSINGLE='single'\n"
        "export EXPORTED=yes\nINLINE=kept # dropped\nQUOTED_INLINE=\"in # quotes\" # dropped\nEQUALS=a=b=c\n"
        "NO_EQUALS_HERE\nEMPTY=\r\nCRLF=windows\r\n", encoding="utf-8")

    assert admin_login.read_env_file(path) == {
        "PLAIN": "value", "SPACED": "padded", "DOUBLE": "quoted value", "SINGLE": "single", "EXPORTED": "yes",
        "INLINE": "kept", "QUOTED_INLINE": "in # quotes", "EQUALS": "a=b=c", "EMPTY": "", "CRLF": "windows"}


def test_a_missing_env_file_reads_as_empty(tmp_path):
    assert admin_login.read_env_file(tmp_path / "nope.env") == {}


def test_env_file_survives_a_byte_order_mark(tmp_path):
    path = tmp_path / ".env"
    path.write_bytes("﻿SUPABASE_URL=https://abc.supabase.co\n".encode())

    assert admin_login.read_env_file(path) == {"SUPABASE_URL": "https://abc.supabase.co"}


@pytest.mark.parametrize("given", [ISSUER, ISSUER + "/", SUPABASE, SUPABASE + "/", f" {ISSUER} "])
def test_the_issuer_and_the_project_address_name_the_same_project(given):
    assert admin_login.normalize_supabase_url(given) == SUPABASE


def test_a_local_supabase_address_is_kept_as_it_is():
    assert admin_login.normalize_supabase_url("http://127.0.0.1:54321/auth/v1") == "http://127.0.0.1:54321"


@pytest.mark.parametrize("given", ["", "abc.supabase.co", "ftp://abc.supabase.co", "https://"])
def test_something_that_is_not_a_web_address_is_refused(given):
    with pytest.raises(ValueError, match="not a web address"):
        admin_login.normalize_supabase_url(given)


def test_the_flag_beats_everything_else(monkeypatch, tmp_path):
    monkeypatch.setenv("SUPABASE_URL", "https://env.supabase.co")
    env_file(tmp_path, monkeypatch, "SUPABASE_URL=https://file.supabase.co\n")

    assert admin_login.resolve_supabase_url("https://flag.supabase.co/") == "https://flag.supabase.co"


def test_the_address_is_looked_up_in_a_fixed_order(monkeypatch, tmp_path):
    env_file(tmp_path, monkeypatch, "SUPABASE_URL=https://file-url.supabase.co\n"
                                    "SUPABASE_ISSUER_URI=https://file-issuer.supabase.co/auth/v1\n")
    order = []

    # each step takes away the winner, so the next one in the order shows
    monkeypatch.setenv("SUPABASE_URL", "https://env-url.supabase.co")
    monkeypatch.setenv("SUPABASE_ISSUER_URI", "https://env-issuer.supabase.co/auth/v1")
    order.append(admin_login.resolve_supabase_url())
    monkeypatch.delenv("SUPABASE_URL")
    order.append(admin_login.resolve_supabase_url())
    monkeypatch.delenv("SUPABASE_ISSUER_URI")
    order.append(admin_login.resolve_supabase_url())
    env_file(tmp_path, monkeypatch, "SUPABASE_ISSUER_URI=https://file-issuer.supabase.co/auth/v1\n")
    order.append(admin_login.resolve_supabase_url())

    assert order == ["https://env-url.supabase.co", "https://env-issuer.supabase.co",
                     "https://file-url.supabase.co", "https://file-issuer.supabase.co"]


def test_an_address_that_is_found_is_not_asked_for(monkeypatch, tmp_path):
    Terminal(monkeypatch)  # any prompt fails the test
    env_file(tmp_path, monkeypatch, f"SUPABASE_ISSUER_URI={ISSUER}\n")

    assert admin_login.resolve_supabase_url() == SUPABASE


def test_an_address_that_is_nowhere_is_asked_for_with_a_hint_to_put_it_in_env(monkeypatch, capsys):
    terminal = Terminal(monkeypatch, typed=[f"{SUPABASE}/"])

    assert admin_login.resolve_supabase_url() == SUPABASE
    assert terminal.prompts == ["Supabase URL (https://<project-ref>.supabase.co): "]
    assert "SUPABASE_URL" in capsys.readouterr().out


def test_an_address_that_is_not_one_stops_the_run_and_says_where_it_came_from(monkeypatch):
    monkeypatch.setenv("SUPABASE_URL", "abc.supabase.co")

    with pytest.raises(SystemExit, match="SUPABASE_URL is not a web address"):
        admin_login.resolve_supabase_url()


def test_nothing_typed_for_the_address_stops_the_run(monkeypatch):
    Terminal(monkeypatch, typed=[""])

    with pytest.raises(SystemExit, match="The Supabase URL is not a web address"):
        admin_login.resolve_supabase_url()


# --- The publishable key ----------------------------------------------------------------------------------


def test_the_key_is_looked_up_under_each_name_the_environment_may_use(monkeypatch, tmp_path):
    env_file(tmp_path, monkeypatch, "SUPABASE_PUBLISHABLE_KEY=from-file\n")
    found = []

    monkeypatch.setenv("NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY", "web-app-name")
    found.append(admin_login.resolve_publishable_key())
    monkeypatch.setenv("SUPABASE_ANON_KEY", "anon-name")
    found.append(admin_login.resolve_publishable_key())
    monkeypatch.setenv("SUPABASE_PUBLISHABLE_KEY", "publishable-name")
    found.append(admin_login.resolve_publishable_key())

    assert found == ["web-app-name", "anon-name", "publishable-name"]


def test_the_environment_beats_the_env_file_for_the_key(monkeypatch, tmp_path):
    env_file(tmp_path, monkeypatch, "SUPABASE_PUBLISHABLE_KEY=from-file\n")
    assert admin_login.resolve_publishable_key() == "from-file"

    monkeypatch.setenv("SUPABASE_ANON_KEY", "from-environment")

    assert admin_login.resolve_publishable_key() == "from-environment"


def test_a_key_that_is_nowhere_is_asked_for_in_plain_text_with_a_hint_where_to_find_it(monkeypatch, capsys):
    terminal = Terminal(monkeypatch, typed=[f" {KEY} "])

    assert admin_login.resolve_publishable_key() == KEY
    assert terminal.prompts == ["Publishable key: "] and terminal.passwords == []
    out = capsys.readouterr().out
    assert "Project Settings -> API" in out and "SUPABASE_PUBLISHABLE_KEY" in out and "not the secret one" in out


def test_nothing_typed_for_the_key_stops_the_run(monkeypatch):
    Terminal(monkeypatch, typed=[""])

    with pytest.raises(SystemExit, match="publishable key is needed"):
        admin_login.resolve_publishable_key()


def jwt(role):
    def part(data):
        return base64.urlsafe_b64encode(json.dumps(data).encode()).rstrip(b"=").decode()

    return f"{part({'alg': 'HS256'})}.{part({'role': role})}.signature"


@pytest.mark.parametrize("secret", ["sb_secret_abcdef", jwt("service_role")], ids=["new-style", "legacy-jwt"])
def test_a_secret_key_is_refused_and_never_echoed(monkeypatch, secret):
    monkeypatch.setenv("SUPABASE_PUBLISHABLE_KEY", secret)

    with pytest.raises(SystemExit) as stop:
        admin_login.resolve_publishable_key()

    assert "secret key" in str(stop.value) and secret not in str(stop.value)


def test_the_legacy_anon_key_and_the_new_publishable_key_are_accepted(monkeypatch):
    for key in (jwt("anon"), "sb_publishable_abc"):
        monkeypatch.setenv("SUPABASE_PUBLISHABLE_KEY", key)
        assert admin_login.resolve_publishable_key() == key


# --- Signing in -------------------------------------------------------------------------------------------


def test_signing_in_posts_the_password_grant_the_way_the_web_app_does(monkeypatch, supabase):
    Terminal(monkeypatch, typed=[EMAIL], passwords=[PASSWORD])

    session = admin_login.sign_in(SUPABASE, KEY)

    sent = supabase.log[0]
    assert sent["url"] == f"{SUPABASE}/auth/v1/token?grant_type=password"
    assert sent["apikey"] == KEY and sent["type"] == "application/json"
    assert sent["body"] == {"email": EMAIL, "password": PASSWORD}
    assert session.email == EMAIL and session.token() == "access-1"
    assert supabase.grants() == ["password"]  # a fresh token is not renewed


def test_an_email_given_up_front_is_not_asked_for_and_the_password_is_never_read_with_input(monkeypatch, supabase):
    terminal = Terminal(monkeypatch, passwords=[PASSWORD])

    session = admin_login.sign_in(SUPABASE, KEY, EMAIL)

    assert session.token() == "access-1"
    assert terminal.prompts == ["Password: "] and terminal.typed == []


def test_a_wrong_password_is_asked_for_again(monkeypatch, supabase, capsys):
    terminal = Terminal(monkeypatch, typed=[""], passwords=["wrong-one", PASSWORD])  # Enter keeps the email

    session = admin_login.sign_in(SUPABASE, KEY, EMAIL)

    assert session.token() == "access-1" and supabase.grants() == ["password", "password"]
    assert "Wrong email or password. 2 attempts left." in capsys.readouterr().err
    assert terminal.prompts == ["Password: ", "Email [staff@example.com]: ", "Password: "]


def test_the_email_can_be_corrected_on_the_next_attempt_and_enter_keeps_it(monkeypatch, supabase):
    Terminal(monkeypatch, typed=["stafff@example.com", "", EMAIL], passwords=["x", "y", PASSWORD])

    session = admin_login.sign_in(SUPABASE, KEY)

    assert session.email == EMAIL
    assert [e["body"]["email"] for e in supabase.log] == ["stafff@example.com", "stafff@example.com", EMAIL]


def test_three_wrong_passwords_give_up(monkeypatch, supabase, capsys):
    Terminal(monkeypatch, typed=["", ""], passwords=["one", "two", "three", PASSWORD])  # the right one is never reached

    with pytest.raises(SystemExit) as stop:
        admin_login.sign_in(SUPABASE, KEY, EMAIL)

    assert supabase.grants() == ["password"] * 3
    err = capsys.readouterr().err
    assert "2 attempts left" in err and "1 attempt left" in err
    assert "Not signed in: 3 attempts failed" in str(stop.value)


def test_an_account_without_a_password_is_pointed_to_setting_one_or_to_the_token(monkeypatch, supabase, capsys):
    # Supabase refuses a Google-only account exactly as it refuses a wrong password, so the hint comes with it
    supabase.accounts = {}
    Terminal(monkeypatch, typed=["", ""], passwords=["anything", "again", "and again"])

    with pytest.raises(SystemExit) as stop:
        admin_login.sign_in(SUPABASE, KEY, "google.user@example.com")

    first_message = capsys.readouterr().err.splitlines()[0]
    for text in (first_message, str(stop.value)):
        assert "Google" in text and "no password" in text and "Forgot password" in text and "ENGLOW_TOKEN" in text


def test_an_empty_email_or_password_is_not_sent_but_uses_an_attempt(monkeypatch, supabase, capsys):
    Terminal(monkeypatch, typed=[""], passwords=["", PASSWORD])

    session = admin_login.sign_in(SUPABASE, KEY, EMAIL)

    assert supabase.grants() == ["password"] and session.token() == "access-1"
    assert "Enter both an email and a password." in capsys.readouterr().err


@pytest.mark.parametrize("error, words", [
    (refusal(400, "email_not_confirmed", "Email not confirmed"), "email is not confirmed"),
    (refusal(429, "over_request_rate_limit", "rate limit"), "Too many attempts"),
    (refusal(429, None, "slow down"), "Too many attempts"),
    (refusal(400, "email_provider_disabled", "Email logins are disabled"), "switched off.*ENGLOW_TOKEN"),
    (refusal(400, "user_banned", "User is banned"), "account is banned"),
    (refusal(401, None, "Invalid API key"), "publishable key.*Project Settings"),
    (refusal(500, "unexpected_failure", "Database error"), r"\(500, unexpected_failure\): Database error"),
], ids=["unconfirmed", "rate-limit", "429", "provider-disabled", "banned", "bad-key", "other"])
def test_any_other_refusal_ends_the_run_at_once_with_its_own_message(monkeypatch, supabase, error, words):
    Terminal(monkeypatch, passwords=[PASSWORD, PASSWORD])
    supabase.errors = [error]

    with pytest.raises(SystemExit, match=words):
        admin_login.sign_in(SUPABASE, KEY, EMAIL)

    assert len(supabase.log) == 1  # no second attempt


def test_the_older_gotrue_answer_for_a_wrong_password_is_recognised_too(monkeypatch, supabase, capsys):
    body = json.dumps({"error": "invalid_grant", "error_description": "Invalid login credentials"}).encode()
    supabase.errors = [urllib.error.HTTPError(SUPABASE, 400, "Bad Request", {}, io.BytesIO(body))]
    Terminal(monkeypatch, typed=[""], passwords=["wrong", PASSWORD])

    assert admin_login.sign_in(SUPABASE, KEY, EMAIL).token() == "access-1"
    assert "Wrong email or password" in capsys.readouterr().err


@pytest.mark.parametrize("error", [
    urllib.error.URLError("[Errno -2] Name or service not known"),
    TimeoutError("timed out"),
    ConnectionResetError("connection reset"),
], ids=["no-host", "timeout", "reset"])
def test_a_network_failure_says_which_host_could_not_be_reached(monkeypatch, supabase, error):
    Terminal(monkeypatch, passwords=[PASSWORD, PASSWORD])
    supabase.errors = [error]

    with pytest.raises(SystemExit) as stop:
        admin_login.sign_in(SUPABASE, KEY, EMAIL)

    assert "Could not reach Supabase at abc.supabase.co" in str(stop.value)
    assert "Check the network and the Supabase URL" in str(stop.value)
    assert len(supabase.log) == 1


def test_an_answer_that_is_not_json_is_reported(monkeypatch):
    page = io.BytesIO(b"<html>maintenance</html>")
    monkeypatch.setattr(urllib.request, "urlopen", lambda request, timeout=None: page)
    Terminal(monkeypatch, passwords=[PASSWORD])

    with pytest.raises(SystemExit, match="not JSON"):
        admin_login.sign_in(SUPABASE, KEY, EMAIL)


def test_an_answer_without_an_access_token_is_reported(monkeypatch):
    monkeypatch.setattr(urllib.request, "urlopen", lambda request, timeout=None: io.BytesIO(b'{"user": {}}'))
    Terminal(monkeypatch, passwords=[PASSWORD])

    with pytest.raises(SystemExit, match="without an access token"):
        admin_login.sign_in(SUPABASE, KEY, EMAIL)


def test_with_no_terminal_the_run_stops_and_names_the_token_instead(monkeypatch, supabase):
    def closed(prompt=""):
        raise EOFError

    monkeypatch.setattr("builtins.input", closed)
    monkeypatch.setattr(getpass, "getpass", closed)

    for email in (None, EMAIL):  # no email asked for, and no password asked for
        with pytest.raises(SystemExit, match="no terminal.*ENGLOW_TOKEN"):
            admin_login.sign_in(SUPABASE, KEY, email)

    assert supabase.log == []


# --- Renewing the token -----------------------------------------------------------------------------------


def signed_in(monkeypatch, supabase, clock):
    Terminal(monkeypatch, passwords=[PASSWORD])
    return admin_login.sign_in(SUPABASE, KEY, EMAIL, clock=clock)


def test_the_token_is_not_renewed_while_more_than_five_minutes_are_left(monkeypatch, supabase):
    clock = Clock()
    session = signed_in(monkeypatch, supabase, clock)

    clock.now += 3600 - 301  # an hour's token with 301 seconds to go

    assert session.token() == "access-1" and supabase.grants() == ["password"]


def test_the_token_is_renewed_with_the_refresh_token_when_less_than_five_minutes_are_left(monkeypatch, supabase):
    clock = Clock()
    session = signed_in(monkeypatch, supabase, clock)

    clock.now += 3600 - 299

    assert session.token() == "access-2"
    renewal = supabase.log[1]
    assert renewal["url"] == f"{SUPABASE}/auth/v1/token?grant_type=refresh_token"
    assert renewal["apikey"] == KEY and renewal["body"] == {"refresh_token": "refresh-1"}
    assert session.token() == "access-2" and supabase.grants() == ["password", "refresh_token"]  # lasts an hour again


def test_each_renewal_uses_the_newest_refresh_token(monkeypatch, supabase):
    clock = Clock()
    session = signed_in(monkeypatch, supabase, clock)

    for _ in range(3):
        clock.now += 3500
        session.token()

    assert [e["body"].get("refresh_token") for e in supabase.log[1:]] == ["refresh-1", "refresh-2", "refresh-3"]
    assert session.token() == "access-4"


def test_a_failed_renewal_keeps_the_token_that_still_has_time_and_says_so_once(monkeypatch, supabase, capsys):
    clock = Clock()
    session = signed_in(monkeypatch, supabase, clock)
    clock.now += 3600 - 200
    supabase.errors = [urllib.error.URLError("network down"), refusal(500, None, "busy")]

    assert session.token() == "access-1" and session.token() == "access-1"

    err = capsys.readouterr().err
    assert err.count("carrying on with the current token") == 1  # said once, not for every request
    assert session.token() == "access-2"  # and the next try renews it


def test_a_failed_renewal_of_a_token_about_to_run_out_stops_the_run(monkeypatch, supabase):
    clock = Clock()
    session = signed_in(monkeypatch, supabase, clock)
    clock.now += 3600 - 10
    supabase.errors = [refusal(400, "refresh_token_not_found", "Invalid Refresh Token: Refresh Token Not Found")]

    with pytest.raises(SystemExit) as stop:
        session.token()

    assert "could not be renewed" in str(stop.value) and "Refresh Token Not Found" in str(stop.value)
    assert "Run the script again to sign in" in str(stop.value)


def test_a_session_without_a_refresh_token_cannot_renew(monkeypatch, supabase):
    clock = Clock()
    session = admin_login.AdminSession(SUPABASE, KEY, EMAIL, {"access_token": "only", "expires_in": 10}, clock)

    with pytest.raises(SystemExit, match="no refresh token"):
        session.token()
    assert supabase.log == []


def test_a_grant_that_does_not_say_how_long_it_lasts_is_taken_for_an_hour():
    clock = Clock()
    session = admin_login.AdminSession(SUPABASE, KEY, EMAIL, {"access_token": "a", "refresh_token": "r"}, clock)

    assert session.seconds_left() == 3600


# --- The password and the tokens stay off the screen ------------------------------------------------------


def shown_text(*captured, error=None, session=None):
    parts = list(captured)
    if error is not None:
        parts += [str(error), repr(error), "".join(traceback.format_exception(error))]
    if session is not None:
        parts += [str(session), repr(session), f"{session}", f"{session!r}", repr([session]), repr({"s": session})]
    return "\n".join(parts)


def test_neither_the_password_nor_a_token_reaches_the_screen_in_a_run_that_signs_in_and_renews(
        monkeypatch, supabase, capsys):
    clock = Clock()
    Terminal(monkeypatch, typed=[""], passwords=["wrong-" + PASSWORD, PASSWORD])
    session = admin_login.sign_in(SUPABASE, KEY, EMAIL, clock=clock)
    clock.now += 3500
    session.token()

    captured = capsys.readouterr()
    text = shown_text(captured.out, captured.err, session=session)
    for secret in (PASSWORD, "access-1", "access-2", "refresh-1", "refresh-2"):
        assert secret not in text, secret


@pytest.mark.parametrize("error", [
    refusal(400, "email_not_confirmed", "Email not confirmed"),
    refusal(500, "unexpected_failure", "Database error"),
    refusal(401, None, "Invalid API key"),
    urllib.error.URLError("network down"),
    TimeoutError("timed out"),
], ids=["unconfirmed", "server", "bad-key", "no-network", "timeout"])
def test_a_failed_sign_in_leaves_the_password_out_of_the_message_the_exception_and_the_traceback(
        monkeypatch, supabase, capsys, error):
    Terminal(monkeypatch, passwords=[PASSWORD])
    supabase.errors = [error]

    with pytest.raises(SystemExit) as stop:
        admin_login.sign_in(SUPABASE, KEY, EMAIL)

    captured = capsys.readouterr()  # the traceback includes the chain of exceptions that led to the exit
    assert PASSWORD not in shown_text(captured.out, captured.err, error=stop.value)


def test_giving_up_on_a_wrong_password_leaves_it_out_of_everything_shown(monkeypatch, supabase, capsys):
    guesses = ["Guess-One-1!", "Guess-Two-2!", "Guess-Three-3!"]
    Terminal(monkeypatch, typed=["", ""], passwords=guesses)

    with pytest.raises(SystemExit) as stop:
        admin_login.sign_in(SUPABASE, KEY, EMAIL)

    captured = capsys.readouterr()
    text = shown_text(captured.out, captured.err, error=stop.value)
    assert not any(guess in text for guess in guesses)


def test_a_failed_renewal_leaves_the_tokens_out_of_what_is_shown(monkeypatch, supabase, capsys):
    clock = Clock()
    session = signed_in(monkeypatch, supabase, clock)
    clock.now += 3600 - 10
    supabase.errors = [refusal(400, "refresh_token_already_used", "Invalid Refresh Token: Already Used")]

    with pytest.raises(SystemExit) as stop:
        session.token()

    captured = capsys.readouterr()
    text = shown_text(captured.out, captured.err, error=stop.value, session=session)
    for secret in (PASSWORD, "access-1", "refresh-1"):
        assert secret not in text, secret


def test_the_session_does_not_keep_the_password(monkeypatch, supabase):
    session = signed_in(monkeypatch, supabase, Clock())

    assert PASSWORD not in repr(vars(session))


# --- What the loaders use ---------------------------------------------------------------------------------


def login_args(**given):
    parser = argparse.ArgumentParser()
    admin_login.add_login_arguments(parser)
    return parser.parse_args([f"--{name.replace('_', '-')}={value}" for name, value in given.items()])


def test_the_loaders_get_an_email_flag_and_a_supabase_url_flag_but_no_password_flag():
    args = login_args(email=EMAIL, supabase_url=SUPABASE)

    assert args.email == EMAIL and args.supabase_url == SUPABASE
    parser = argparse.ArgumentParser()
    admin_login.add_login_arguments(parser)
    assert not any("password" in option for action in parser._actions for option in action.option_strings)
    with pytest.raises(SystemExit):  # an unknown flag is refused, so the password cannot end up in the shell history
        parser.parse_args(["--password", "x"])


class Backend:
    """GET /api/user/me for the account that signed in, with the role it has; every request is kept in `log`."""

    def __init__(self, supabase, role):
        self.supabase, self.role, self.log = supabase, role, []

    def __call__(self, request, timeout=None):
        if request.full_url.startswith(SUPABASE):
            return self.supabase(request, timeout)
        method, path = request.get_method(), request.full_url.removeprefix(BASE)
        self.log.append((method, path, request.get_header("Authorization")))
        assert (method, path) == ("GET", "/api/user/me")
        return io.BytesIO(json.dumps({"id": "u-1", "email": EMAIL, "role": self.role}).encode())


def test_the_token_in_the_environment_wins_and_nothing_is_asked_or_sent(monkeypatch, supabase):
    monkeypatch.setenv("ENGLOW_TOKEN", "from-the-environment")
    terminal = Terminal(monkeypatch)  # any prompt fails the test

    token = admin_login.admin_token(BASE, login_args())

    assert token() == "from-the-environment" and token() == "from-the-environment"
    assert terminal.prompts == [] and supabase.log == []


def test_a_blank_token_in_the_environment_does_not_count(monkeypatch, supabase):
    monkeypatch.setenv("ENGLOW_TOKEN", "")
    monkeypatch.setenv("SUPABASE_ISSUER_URI", ISSUER)
    monkeypatch.setenv("SUPABASE_PUBLISHABLE_KEY", KEY)
    Terminal(monkeypatch, passwords=[PASSWORD])
    monkeypatch.setattr(urllib.request, "urlopen", Backend(supabase, "STAFF"))

    token = admin_login.admin_token(BASE, login_args(email=EMAIL))

    assert token() == "access-1" and supabase.grants() == ["password"]


@pytest.mark.parametrize("role", ["STAFF", "ADMIN"])
def test_a_staff_or_admin_account_signs_in_and_is_greeted_with_its_role(monkeypatch, supabase, capsys, role):
    monkeypatch.setenv("SUPABASE_URL", SUPABASE)
    monkeypatch.setenv("SUPABASE_PUBLISHABLE_KEY", KEY)
    backend = Backend(supabase, role)
    monkeypatch.setattr(urllib.request, "urlopen", backend)
    Terminal(monkeypatch, passwords=[PASSWORD])

    token = admin_login.admin_token(BASE, login_args(email=EMAIL))

    assert token() == "access-1"
    assert backend.log == [("GET", "/api/user/me", "Bearer access-1")]
    out = capsys.readouterr().out
    assert f"Signed in as {EMAIL} ({role})." in out and "typed hidden" in out and SUPABASE in out


@pytest.mark.parametrize("role", ["LEARNER", None, "SUPERUSER"])
def test_an_account_that_is_not_staff_or_admin_is_stopped_before_anything_is_created(monkeypatch, supabase, role):
    monkeypatch.setenv("SUPABASE_URL", SUPABASE)
    monkeypatch.setenv("SUPABASE_PUBLISHABLE_KEY", KEY)
    backend = Backend(supabase, role)
    monkeypatch.setattr(urllib.request, "urlopen", backend)
    Terminal(monkeypatch, passwords=[PASSWORD])

    with pytest.raises(SystemExit) as stop:
        admin_login.admin_token(BASE, login_args(email=EMAIL))

    assert f"role is {role or 'unknown'}" in str(stop.value)
    assert "only a STAFF or ADMIN account can load papers" in str(stop.value)
    assert "Nothing was created" in str(stop.value)
    assert len(backend.log) == 1  # only the role lookup


def test_the_supabase_url_flag_beats_the_environment(monkeypatch, supabase):
    monkeypatch.setenv("SUPABASE_URL", "https://other.supabase.co")
    monkeypatch.setenv("SUPABASE_PUBLISHABLE_KEY", KEY)
    monkeypatch.setattr(urllib.request, "urlopen", Backend(supabase, "STAFF"))
    Terminal(monkeypatch, passwords=[PASSWORD])

    admin_login.admin_token(BASE, login_args(email=EMAIL, supabase_url=ISSUER))

    assert supabase.log[0]["url"].startswith(SUPABASE + "/auth/v1/token")


def test_url_and_key_missing_everywhere_are_asked_for_before_the_email_and_password(monkeypatch, supabase):
    monkeypatch.setattr(urllib.request, "urlopen", Backend(supabase, "STAFF"))
    terminal = Terminal(monkeypatch, typed=[SUPABASE, KEY, EMAIL], passwords=[PASSWORD])

    admin_login.admin_token(BASE, login_args())

    assert terminal.prompts == ["Supabase URL (https://<project-ref>.supabase.co): ", "Publishable key: ",
                                "Email: ", "Password: "]


def test_a_key_asked_for_with_the_wrong_value_is_explained(monkeypatch, supabase):
    monkeypatch.setenv("SUPABASE_URL", SUPABASE)
    monkeypatch.setenv("SUPABASE_PUBLISHABLE_KEY", "not-the-key")
    Terminal(monkeypatch, passwords=[PASSWORD])

    with pytest.raises(SystemExit, match="did not accept the publishable key"):
        admin_login.admin_token(BASE, login_args(email=EMAIL))


# --- admin_api.call takes a token or a function returning one ---------------------------------------------


def test_call_asks_a_token_function_before_every_attempt_so_a_retry_sends_a_fresh_token(monkeypatch):
    sent, tokens = [], iter(["first", "second", "third"])

    def urlopen(request, timeout=None):
        sent.append(request.get_header("Authorization"))
        if len(sent) == 1:
            raise urllib.error.HTTPError(BASE, 401, "Unauthorized", {}, io.BytesIO(b"expired"))
        return io.BytesIO(b'{"ok": true}')

    monkeypatch.setattr(urllib.request, "urlopen", urlopen)
    monkeypatch.setattr(admin_api.time, "sleep", lambda _seconds: None)

    assert admin_api.call(BASE, lambda: next(tokens), "GET", "/x", retries=1) == {"ok": True}
    assert admin_api.call(BASE, lambda: next(tokens), "GET", "/y") == {"ok": True}

    assert sent == ["Bearer first", "Bearer second", "Bearer third"]


def test_call_still_takes_a_plain_token(monkeypatch):
    sent = []

    def urlopen(request, timeout=None):
        sent.append(request.get_header("Authorization"))
        return io.BytesIO(b"")

    monkeypatch.setattr(urllib.request, "urlopen", urlopen)

    admin_api.call(BASE, "plain-token", "GET", "/x")

    assert sent == ["Bearer plain-token"]


def test_the_login_module_is_standard_library_only():
    source = (REPO / "scripts" / "admin_login.py").read_text(encoding="utf-8")
    imports = {line.split()[1].split(".")[0] for line in source.splitlines() if line.startswith(("import ", "from "))}

    assert imports <= set(sys.stdlib_module_names) | {"admin_api"}
