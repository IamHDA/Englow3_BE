"""Sign in to Supabase from the terminal, for the admin loaders (load_ielts_trial.py, load_level_check.py).
Standard library only.

The loaders call the admin API with the Supabase access token of a STAFF or ADMIN account. When ENGLOW_TOKEN is set
that token is used as it is. Otherwise the loader asks for the account's email and password (the password is typed
hidden) and signs in to Supabase itself, the same password sign-in the web app uses:

    POST <supabase url>/auth/v1/token?grant_type=password        apikey: <publishable key>

The session lives in memory only. The password is sent to Supabase and nowhere else; neither it nor a token is
printed, logged or written to a file, and an error shows only what Supabase says about it. The access token lasts an
hour, so token() hands out the current one and renews it with the refresh token when less than five minutes are left:
the loaders ask for it before every request, which keeps a long run (several papers with audio) signed in.

Two settings say which Supabase project to sign in to. Each is looked up in the environment, then in the repository's
.env, and asked for when it is nowhere (put them in .env and only the email and password are asked):

    SUPABASE_URL              https://<project-ref>.supabase.co. SUPABASE_ISSUER_URI, which the backend already has
                              (https://<project-ref>.supabase.co/auth/v1), works too. Or --supabase-url.
    SUPABASE_PUBLISHABLE_KEY  the public key of Supabase -> Project Settings -> API (SUPABASE_ANON_KEY and the web
                              app's NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY are read as well). It is public, so it is
                              asked for in plain text; a secret key is refused.
"""

import base64
import getpass
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

HERE = str(Path(__file__).resolve().parent)
if HERE not in sys.path:
    sys.path.insert(0, HERE)
from admin_api import call  # noqa: E402

ENV_FILE = Path(__file__).resolve().parent.parent / ".env"
URL_NAMES = ("SUPABASE_URL", "SUPABASE_ISSUER_URI")
KEY_NAMES = ("SUPABASE_PUBLISHABLE_KEY", "SUPABASE_ANON_KEY", "NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY")
BACK_OFFICE_ROLES = ("STAFF", "ADMIN")  # who /api/admin accepts

LOGIN_TIMEOUT = 30  # seconds
MAX_ATTEMPTS = 3  # passwords tried before giving up
REFRESH_MARGIN = 300  # seconds: renew the token when less than this is left
EXPIRY_GRACE = 30  # seconds: a token this close to its end is as good as gone

NO_PASSWORD_HINT = ("An account made with Google has no password: set one with Forgot password on the sign-in page, "
                    "or use ENGLOW_TOKEN.")
NO_TERMINAL = ("There is no terminal to ask for the email and password. Run the script in a terminal, or set "
               "ENGLOW_TOKEN to a STAFF or ADMIN access token.")


class LoginError(Exception):
    """A refusal from Supabase, or no answer from it, already worded for the person at the terminal."""

    def __init__(self, message, code=None, status=None):
        super().__init__(message)
        self.code, self.status = code, status


# --- Which project, which key ---------------------------------------------------------------------------


def read_env_file(path=None):
    """The KEY=VALUE lines of the repository's .env (comments, `export`, quotes and trailing comments dropped).
    A missing or unreadable file reads as empty."""
    try:
        text = (ENV_FILE if path is None else path).read_text(encoding="utf-8-sig")
    except (OSError, UnicodeDecodeError):
        return {}
    values = {}
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        if line.startswith("export ") or line.startswith("export\t"):
            line = line[len("export"):].lstrip()
        name, equals, value = line.partition("=")
        if equals and name.strip():
            values[name.strip()] = _plain_value(value.strip())
    return values


def _plain_value(value):
    if value[:1] in ("'", '"'):
        end = value.find(value[0], 1)
        if end != -1:
            return value[1:end]
    return re.split(r"\s#", value, maxsplit=1)[0].strip()


def _setting(names):
    """(name, value) of the first of names that is set, in the environment and then in .env; (None, None) if none."""
    for source in (os.environ, read_env_file()):
        for name in names:
            value = (source.get(name) or "").strip()
            if value:
                return name, value
    return None, None


def normalize_supabase_url(value):
    """The project address without a trailing slash or the /auth/v1 that SUPABASE_ISSUER_URI ends in.
    ValueError when it is not a web address."""
    url = value.strip().rstrip("/").removesuffix("/auth/v1").rstrip("/")
    parts = urllib.parse.urlsplit(url)
    if parts.scheme not in ("https", "http") or not parts.hostname:
        raise ValueError("not a web address such as https://<project-ref>.supabase.co")
    return url


def resolve_supabase_url(flag=None):
    """The Supabase project address: --supabase-url, SUPABASE_URL, SUPABASE_ISSUER_URI (environment, then .env),
    else asked for."""
    source, value = ("--supabase-url", flag) if flag else _setting(URL_NAMES)
    if not value:
        print("No Supabase URL: set SUPABASE_URL (or SUPABASE_ISSUER_URI) in .env to stop being asked.", flush=True)
        source, value = "The Supabase URL", _ask("Supabase URL (https://<project-ref>.supabase.co): ")
    try:
        return normalize_supabase_url(value or "")
    except ValueError as error:
        sys.exit(f"{source} is {error}.")


def _is_secret_key(key):
    """A service-role key must never be typed into a terminal: the new sb_secret_ keys and the old service_role JWT."""
    if key.startswith("sb_secret_"):
        return True
    parts = key.split(".")
    if len(parts) != 3:
        return False
    try:
        claims = json.loads(base64.urlsafe_b64decode(parts[1] + "=" * (-len(parts[1]) % 4)))
        return claims.get("role") == "service_role"
    except (ValueError, AttributeError):
        return False


def resolve_publishable_key():
    """The publishable (anon) key: SUPABASE_PUBLISHABLE_KEY, SUPABASE_ANON_KEY or the web app's
    NEXT_PUBLIC_SUPABASE_PUBLISHABLE_KEY (environment, then .env), else asked for."""
    source, value = _setting(KEY_NAMES)
    if not value:
        print("No publishable key. It is the public key in Supabase -> Project Settings -> API (not the secret one); "
              "put it in .env as SUPABASE_PUBLISHABLE_KEY to stop being asked.", flush=True)
        source, value = "The key", _ask("Publishable key: ")
    if not value:
        sys.exit("A publishable key is needed to sign in.")
    if _is_secret_key(value):
        sys.exit(f"{source} is a secret key. Use the publishable (anon) key from Supabase -> Project Settings -> API.")
    return value


# --- Talking to Supabase --------------------------------------------------------------------------------


def _ask(prompt):
    try:
        return input(prompt).strip()
    except (EOFError, OSError):
        raise SystemExit(NO_TERMINAL) from None


def _ask_password(prompt):
    try:
        return getpass.getpass(prompt)
    except (EOFError, OSError):
        raise SystemExit(NO_TERMINAL) from None


def _refusal(error):
    """What Supabase answered to a refused request, as a LoginError. Only its code and message are used."""
    try:
        body = json.loads(error.read().decode())
    except (ValueError, OSError):
        body = None
    body = body if isinstance(body, dict) else {}
    code = body.get("error_code") or (body.get("error") if isinstance(body.get("error"), str) else None)
    message = str(body.get("msg") or body.get("error_description") or body.get("message") or error.reason or "")[:200]
    status = error.code
    if code == "invalid_credentials" or "invalid login credentials" in message.lower():
        return LoginError("Wrong email or password.", "invalid_credentials", status)
    if code == "email_not_confirmed":
        text = "The email is not confirmed yet. Open the confirmation email from Englow3, then try again."
    elif code in ("over_request_rate_limit", "over_email_send_rate_limit") or status == 429:
        text = "Too many attempts. Wait a few minutes, then try again."
    elif code in ("provider_disabled", "email_provider_disabled"):
        text = "Email and password sign-in is switched off for this Supabase project. Use ENGLOW_TOKEN."
    elif code == "user_banned":
        text = "This account is banned."
    elif status in (401, 403) and "api key" in message.lower():
        text = ("Supabase did not accept the publishable key. Copy it again from Supabase -> Project Settings -> API "
                "into SUPABASE_PUBLISHABLE_KEY.")
    else:
        text = f"Supabase refused the request ({status}{', ' + str(code) if code else ''}): {message}"
    return LoginError(text, str(code) if code else None, status)


def _post(supabase_url, api_key, grant, body):
    """One call to Supabase's token endpoint (grant is password or refresh_token); the answer holds the new tokens.
    Raises LoginError for every failure, with nothing of the request in it."""
    url = f"{supabase_url}/auth/v1/token?grant_type={grant}"
    request = urllib.request.Request(url, data=json.dumps(body).encode(), method="POST")
    request.add_header("apikey", api_key)
    request.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(request, timeout=LOGIN_TIMEOUT) as response:
            answer = json.loads(response.read().decode())
    except urllib.error.HTTPError as error:
        raise _refusal(error) from None
    except OSError as error:  # no network, no such host, timed out
        host = urllib.parse.urlsplit(supabase_url).netloc
        reason = getattr(error, "reason", None) or error
        raise LoginError(f"Could not reach Supabase at {host} ({reason}). Check the network and the Supabase URL.",
                         "network") from None
    except ValueError:
        raise LoginError("Supabase answered with something that is not JSON. Check the Supabase URL.",
                         "bad_response") from None
    if not isinstance(answer, dict) or not isinstance(answer.get("access_token"), str) or not answer["access_token"]:
        raise LoginError("Supabase answered without an access token.", "bad_response")
    return answer


class AdminSession:
    """The signed-in account's Supabase session, in memory only. token() is what the admin API calls send."""

    def __init__(self, supabase_url, api_key, email, grant, clock=time.monotonic):
        self.email = email
        self._supabase_url, self._api_key, self._clock = supabase_url, api_key, clock
        self._refresh_token, self._warned = None, False
        self._store(grant)

    def __repr__(self):  # never the tokens, whatever formats this object
        return f"AdminSession({self.email!r})"

    def _store(self, grant):
        self._access_token = grant["access_token"]
        self._refresh_token = grant.get("refresh_token") or self._refresh_token
        lifetime = grant.get("expires_in")
        self._expires = self._clock() + (lifetime if isinstance(lifetime, (int, float)) and lifetime > 0 else 3600)

    def seconds_left(self):
        return self._expires - self._clock()

    def token(self):
        """The access token, renewed first when less than REFRESH_MARGIN seconds of it are left."""
        if self.seconds_left() < REFRESH_MARGIN:
            self._renew()
        return self._access_token

    def _renew(self):
        try:
            if not self._refresh_token:
                raise LoginError("there is no refresh token", "no_refresh_token")
            self._store(_post(self._supabase_url, self._api_key, "refresh_token",
                              {"refresh_token": self._refresh_token}))
        except LoginError as error:
            if self.seconds_left() < EXPIRY_GRACE:
                sys.exit(f"The sign-in ran out and could not be renewed ({error}). Run the script again to sign in.")
            if not self._warned:  # the current token still works; try again with the next request
                self._warned = True
                print(f"Could not renew the sign-in ({error}); carrying on with the current token.",
                      file=sys.stderr, flush=True)


def sign_in(supabase_url, api_key, email=None, attempts=MAX_ATTEMPTS, clock=time.monotonic):
    """Asks for the password (and the email unless given) and signs in; AdminSession, or exit when it cannot.
    A wrong password is asked for again, up to `attempts` times; any other refusal ends the run at once."""
    for attempt in range(1, attempts + 1):
        if not email or attempt > 1:
            email = _ask(f"Email [{email}]: " if email else "Email: ") or email
        password = _ask_password("Password: ")
        if not email or not password:
            print("Enter both an email and a password.", file=sys.stderr, flush=True)
            continue
        try:
            grant = _post(supabase_url, api_key, "password", {"email": email, "password": password})
        except LoginError as error:
            if error.code != "invalid_credentials":
                sys.exit(str(error))
            left = attempts - attempt
            hint = f" {NO_PASSWORD_HINT}" if attempt == 1 else ""
            more = f" {left} attempt{'s' if left != 1 else ''} left." if left else ""
            print(f"Wrong email or password.{more}{hint}", file=sys.stderr, flush=True)
            continue
        return AdminSession(supabase_url, api_key, email, grant, clock)
    sys.exit(f"Not signed in: {attempts} attempts failed. {NO_PASSWORD_HINT}")


# --- What the loaders use -------------------------------------------------------------------------------


def add_login_arguments(parser):
    group = parser.add_argument_group("sign-in", "used when ENGLOW_TOKEN is not set; the password is never a flag")
    group.add_argument("--email", help="the STAFF or ADMIN account to sign in with (asked for when omitted)")
    group.add_argument("--supabase-url",
                       help="the Supabase project, https://<project-ref>.supabase.co (default: SUPABASE_URL or "
                            "SUPABASE_ISSUER_URI from the environment or .env, else asked for)")


def admin_token(base, args):
    """What the loader passes to admin_api.call: a function returning the access token.

    ENGLOW_TOKEN, when set, is used as it is and nothing is asked. Otherwise the account signs in from the terminal
    and GET /api/user/me confirms it is STAFF or ADMIN before the loader creates anything."""
    fixed = os.environ.get("ENGLOW_TOKEN")
    if fixed:
        return lambda: fixed
    supabase_url = resolve_supabase_url(args.supabase_url)
    api_key = resolve_publishable_key()
    print(f"Signing in at {supabase_url} with a STAFF or ADMIN account. The password is typed hidden and goes "
          "only to Supabase.", flush=True)
    session = sign_in(supabase_url, api_key, args.email)
    me = call(base, session.token, "GET", "/api/user/me", retries=3)
    role = me.get("role") if isinstance(me, dict) else None
    if role not in BACK_OFFICE_ROLES:
        sys.exit(f"{session.email} is signed in but its role is {role or 'unknown'}; only a STAFF or ADMIN account can "
                 "load papers. Nothing was created.")
    print(f"Signed in as {me.get('email') or session.email} ({role}).", flush=True)
    return session.token
