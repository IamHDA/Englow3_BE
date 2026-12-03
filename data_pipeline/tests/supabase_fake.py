"""A pretend Supabase Auth and a pretend keyboard for the admin loaders' sign-in tests: what
`urllib.request.urlopen` answers for `<url>/auth/v1/token`, and the answers typed at `input` and `getpass`. Not a test
module; the loader tests and test_admin_login.py share it.

It behaves like GoTrue where the sign-in depends on it: a wrong password and an account with no password (one made
with Google) are refused the same way, every refresh token works once, and each token is new."""

from __future__ import annotations

import getpass
import io
import json
import urllib.error
import urllib.parse

SUPABASE = "https://abc.supabase.co"
KEY = "sb_publishable_test"
EMAIL = "staff@example.com"
PASSWORD = "Correct-Horse-9!"


def refusal(status, code=None, message="", **extra):
    """The HTTPError urlopen raises for a refused request, with a GoTrue-shaped JSON body."""
    body = {"code": status, **({"error_code": code} if code else {}), "msg": message, **extra}
    return urllib.error.HTTPError(SUPABASE, status, message, {}, io.BytesIO(json.dumps(body).encode()))


class FakeSupabase:
    """`accounts` maps email to password. `expires_in` is what each grant says its token lasts. Every request is in
    `log`; `errors` holds what to raise next, first to last, instead of answering; `refuse_refresh` refuses renewals."""

    def __init__(self, accounts=None, expires_in=3600):
        self.accounts = {EMAIL: PASSWORD} if accounts is None else accounts
        self.expires_in = expires_in
        self.log: list[dict] = []
        self.errors: list[BaseException] = []
        self.refuse_refresh: BaseException | None = None  # raised for every refresh once set; sign-in is unaffected
        self.issued = 0
        self.valid_refresh: dict[str, str] = {}  # refresh token -> email, only the newest of each session

    def __call__(self, request, timeout=None):
        url = urllib.parse.urlsplit(request.full_url)
        assert url.path == "/auth/v1/token", f"unexpected request {request.full_url}"
        grant = urllib.parse.parse_qs(url.query)["grant_type"][0]
        body = json.loads(request.data)
        self.log.append({"grant": grant, "apikey": request.get_header("Apikey"),
                         "type": request.get_header("Content-type"), "body": body, "url": request.full_url})
        if self.errors:
            raise self.errors.pop(0)
        if request.get_header("Apikey") != KEY:
            raise refusal(401, None, "Invalid API key", hint="Double check your Supabase API key.")
        if grant == "password":
            if self.accounts.get(body["email"]) != body["password"] or not body["password"]:
                raise refusal(400, "invalid_credentials", "Invalid login credentials")
            email = body["email"]
        elif grant == "refresh_token":
            if self.refuse_refresh is not None:
                raise self.refuse_refresh
            email = self.valid_refresh.pop(body["refresh_token"], None)
            if email is None:
                raise refusal(400, "refresh_token_already_used", "Invalid Refresh Token: Already Used")
        else:
            raise AssertionError(f"unexpected grant {grant}")
        self.issued += 1
        refresh = f"refresh-{self.issued}"
        self.valid_refresh[refresh] = email
        grant_body = {"access_token": f"access-{self.issued}", "token_type": "bearer", "expires_in": self.expires_in,
                      "refresh_token": refresh, "user": {"email": email}}
        return io.BytesIO(json.dumps(grant_body).encode())

    def grants(self):
        return [entry["grant"] for entry in self.log]


class Router:
    """One urlopen for a whole run: Supabase's address goes to `supabase`, everything else to `backend`."""

    def __init__(self, supabase, backend):
        self.supabase, self.backend = supabase, backend

    def __call__(self, request, timeout=None):
        target = self.supabase if request.full_url.startswith(SUPABASE) else self.backend
        return target(request, timeout)


class Terminal:
    """The person at the keyboard: what is typed at each `input` and `getpass` prompt, and the prompts shown."""

    def __init__(self, monkeypatch, typed=(), passwords=()):
        self.typed, self.passwords, self.prompts = list(typed), list(passwords), []
        monkeypatch.setattr("builtins.input", self.input)
        monkeypatch.setattr(getpass, "getpass", self.getpass)

    def input(self, prompt=""):
        self.prompts.append(prompt)
        if not self.typed:
            raise AssertionError(f"asked for input {prompt!r} with nothing typed")
        return self.typed.pop(0)

    def getpass(self, prompt="Password: "):
        self.prompts.append(prompt)
        if not self.passwords:
            raise AssertionError(f"asked for a password {prompt!r} with none typed")
        return self.passwords.pop(0)
