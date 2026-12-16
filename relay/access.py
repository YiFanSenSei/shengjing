"""Local-only team invitation administration. Use python -m relay.access --help."""

import argparse
from collections import deque
from contextlib import closing
from datetime import datetime, timedelta, timezone
from hashlib import sha256
from pathlib import Path
import re
import secrets
import sqlite3
import sys
from threading import Lock
from time import monotonic, time


DB = Path(__file__).resolve().parents[1] / "private" / "relay" / "usage.sqlite3"
BEIJING = timezone(timedelta(hours=8))
# Preserve existing database values, even when switching model providers.
MODES = {"mock": (0, "m"), "deepseek": (1, "l"), "whu": (2, "w")}


def day_at(now):
    return datetime.fromtimestamp(now, BEIJING).date().isoformat()


class Denied(Exception):
    """Only these generic errors may be sent to the client."""

    def __init__(self, status):
        self.status = status
        self.reason = {401: "auth", 403: "expired", 429: "limit"}[status]
        super().__init__(self.reason)


class PublicDemo:
    """One process, short-lived in-memory capabilities and a persistent shared daily cap."""

    DAILY_LIMIT = 500
    TTL = 120
    ISSUES_PER_MINUTE = 30
    PLANS_PER_MINUTE = 12

    def __init__(self, budget):
        if budget is None or budget.limit != self.DAILY_LIMIT:
            raise ValueError("public demo requires its fixed daily limit")
        self.budget = budget
        self._lock = Lock()
        self._issued = deque()
        self._attempted = deque()
        self._pending = {}  # digest -> monotonic expiry, bounded by the issue window and TTL

    @staticmethod
    def _allow(window, limit, now):
        while window and window[0] <= now - 60:
            window.popleft()
        if len(window) >= limit:
            raise Denied(429)

    def issue(self):
        with self._lock:
            self._allow(self._issued, self.ISSUES_PER_MINUTE, monotonic())
            with closing(self.budget.connect()) as db:
                if self.budget.remaining(db, day_at(time())) <= 0:
                    raise Denied(429)
            now = monotonic()
            self._pending = {digest: expiry for digest, expiry in self._pending.items() if expiry > now}
            token = "sj_d_" + secrets.token_urlsafe(24)
            self._pending[sha256(token.encode("ascii")).digest()] = now + self.TTL
            self._issued.append(now)
        return {"source": "deepseek", "remaining": 1, "expiresIn": self.TTL, "token": token}

    def authenticate(self, header):
        match = re.fullmatch(r"Bearer (sj_d_[A-Za-z0-9_-]{32})", header)
        if not match:
            raise Denied(401)
        digest = sha256(match[1].encode("ascii")).digest()
        with self._lock:
            expires = self._pending.get(digest)
            if expires is None:
                raise Denied(401)
            if expires <= monotonic():
                del self._pending[digest]
                raise Denied(403)
        return DemoGrant(self, digest, expires)

    def consume(self, digest, expires):
        # Two simultaneous HTTP requests can both authenticate before either
        # finishes reading JSON. Only one can reserve a paid call for this token.
        with self._lock:
            if self._pending.get(digest) != expires or expires <= monotonic():
                raise Denied(403)
            self._allow(self._attempted, self.PLANS_PER_MINUTE, monotonic())
            with closing(self.budget.connect()) as db:
                db.execute("BEGIN IMMEDIATE")
                if expires <= monotonic():
                    raise Denied(403)
                day = day_at(time())
                if not self.budget.reserve_in(db, day):
                    raise Denied(429)
                db.commit()
            del self._pending[digest]
            self._attempted.append(monotonic())
            return day


class DemoGrant:
    source = "deepseek"

    def __init__(self, pool, digest, expires):
        self.pool, self.digest, self.expires = pool, digest, expires
        self.budget = pool.budget

    def reserve(self):
        return self.pool.consume(self.digest, self.expires)

    def check(self):
        # After consume(), the token is gone. An already running call must
        # still respect its original expiry, even while receiving a reply.
        if self.expires <= monotonic():
            raise Denied(403)


class Invites:
    """Only a digest of the 192-bit bearer secret is stored. IDs are public handles."""

    def __init__(self, path):
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, mode=0o700, exist_ok=True)
        with closing(self.connect()) as db:
            db.executescript("""
                CREATE TABLE IF NOT EXISTS invites (
                    id TEXT PRIMARY KEY, digest BLOB UNIQUE NOT NULL,
                    live INTEGER NOT NULL, expires INTEGER NOT NULL, revoked INTEGER NOT NULL DEFAULT 0,
                    daily_limit INTEGER NOT NULL, day TEXT, used INTEGER NOT NULL DEFAULT 0
                );
                CREATE TABLE IF NOT EXISTS cooldown (
                    id TEXT NOT NULL, until REAL NOT NULL
                );
                CREATE INDEX IF NOT EXISTS cooldown_until ON cooldown(until);
            """)

    def connect(self):
        db = sqlite3.connect(self.path, isolation_level=None, timeout=1)
        db.row_factory = sqlite3.Row
        return db

    def issue(self, *, live=False, hours=24, daily_limit=10, provider="whu"):
        if (type(live) is not bool or type(hours) is not int or not 1 <= hours <= 168
                or type(daily_limit) is not int or not 1 <= daily_limit <= 10000):
            raise ValueError("invalid invitation settings")
        if provider not in ("whu", "deepseek"):
            raise ValueError("unknown model provider")
        mode, prefix = MODES[provider if live else "mock"]
        code = f"sj_{prefix}_" + secrets.token_urlsafe(24)
        handle = secrets.token_hex(5)
        with closing(self.connect()) as db:
            db.execute("""INSERT INTO invites(id, digest, live, expires, daily_limit)
                VALUES(?, ?, ?, ?, ?)""",
                       (handle, sha256(code.encode()).digest(), mode,
                        int(time()) + hours * 3600, daily_limit))
        return handle, code

    def revoke(self, handle):
        with closing(self.connect()) as db:
            return db.execute("UPDATE invites SET revoked=1 WHERE id=? AND revoked=0",
                              (handle,)).rowcount == 1

    def entries(self):
        with closing(self.connect()) as db:
            return db.execute("""SELECT id, live, expires, revoked, daily_limit, day, used
                                 FROM invites ORDER BY expires, id""").fetchall()

    def authenticate(self, header, budget, *, provider=None):
        if provider is None:
            provider = "mock" if budget is None else "whu"
        match = re.fullmatch(r"Bearer (sj_([mlw])_[A-Za-z0-9_-]{32})", header)
        if (not match or provider not in MODES or match[2] != MODES[provider][1]
                or (provider == "mock") != (budget is None)):
            raise Denied(401)
        grant = Grant(self, sha256(match[1].encode()).digest(), budget, provider)
        grant.check()
        return grant


class Grant:
    """Per-request handle. Recheck at use, even if HTTP input took a while."""

    def __init__(self, invites, digest, budget, source):
        self.invites, self.digest, self.budget = invites, digest, budget
        self.source = source

    def _lookup(self, db, now):
        row = db.execute("SELECT * FROM invites WHERE digest=? AND live=?",
                         (self.digest, MODES[self.source][0])).fetchone()
        if row is None:
            raise Denied(401)
        if row["revoked"] or row["expires"] <= now:
            raise Denied(403)
        return row

    def check(self):
        with closing(self.invites.connect()) as db:
            self._lookup(db, time())

    def info(self):
        with closing(self.invites.connect()) as db:
            db.execute("BEGIN")
            now = int(time())
            row = self._lookup(db, now)
            day = day_at(now)
            remaining = row["daily_limit"] - (row["used"] if row["day"] == day else 0)
            if self.budget is not None:
                remaining = min(remaining, self.budget.remaining(db, day))
            return {"source": self.source,
                    "remaining": max(0, remaining), "expiresIn": row["expires"] - now}

    def reserve(self):
        # The global and individual limits must commit or roll back together, even
        # across processes. Closing an uncommitted connection rolls back on failure.
        with closing(self.invites.connect()) as db:
            db.execute("BEGIN IMMEDIATE")
            now = time()
            row = self._lookup(db, now)
            day = day_at(now)
            used = row["used"] if row["day"] == day else 0
            if used >= row["daily_limit"]:
                raise Denied(429)
            # At most five rolling 60-second cooldowns per invite. No IP or task log.
            db.execute("DELETE FROM cooldown WHERE until<=?", (now,))
            if db.execute("SELECT count(*) FROM cooldown WHERE id=?", (row["id"],)).fetchone()[0] >= 5:
                raise Denied(429)
            if self.budget is not None and not self.budget.reserve_in(db, day):
                raise Denied(429)
            db.execute("UPDATE invites SET day=?, used=? WHERE id=?", (day, used + 1, row["id"]))
            db.execute("INSERT INTO cooldown VALUES(?, ?)", (row["id"], now + 60))
            db.commit()
            return day


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--db", type=Path, default=DB, help="private database shared with relay.server")
    sub = parser.add_subparsers(dest="action", required=True)
    issue = sub.add_parser("issue", allow_abbrev=False, help="show a new invitation once, on a terminal")
    issue.add_argument("--live", action="store_true", help="authorize the specified live service")
    issue.add_argument("--provider", choices=("whu", "deepseek"), help="live service (default whu)")
    issue.add_argument("--hours", type=int, default=24)
    issue.add_argument("--daily-limit", type=int, default=10)
    sub.add_parser("list", help="show IDs and daily usage without secrets")
    sub.add_parser("revoke", help="disable this ID immediately").add_argument("id")
    args = parser.parse_args(argv)
    if args.action == "issue" and args.provider and not args.live:
        parser.error("--provider requires --live")
    if args.action == "issue" and not sys.stdout.isatty():
        parser.error("issue requires a terminal; do not redirect invitation codes")
    try:
        invites = Invites(args.db)
        if args.action == "issue":
            provider = args.provider or "whu"
            handle, code = invites.issue(live=args.live, hours=args.hours, daily_limit=args.daily_limit,
                                         provider=provider)
            print(handle, provider.upper() if args.live else "MOCK", f"{args.hours}h",
                  f"{args.daily_limit}/day", "code (shown once):", code)
        elif args.action == "revoke":
            if not re.fullmatch("[0-9a-f]{10}", args.id) or not invites.revoke(args.id):
                parser.error("unknown or already revoked ID")
            print("Revoked", args.id)
        else:
            print("ID         mode state   expires (Beijing)   today/limit")
            now = time()
            for row in invites.entries():
                state = "revoked" if row["revoked"] else "expired" if row["expires"] <= now else "active"
                expiry = datetime.fromtimestamp(row["expires"], BEIJING).isoformat(" ", "seconds")[:19]
                used = row["used"] if row["day"] == day_at(now) else 0
                mode = {value: name.upper() for name, (value, _) in MODES.items()}
                print(row["id"], mode.get(row["live"], "?"), state.ljust(7),
                      expiry, f"{used}/{row['daily_limit']}")
    except ValueError:
        parser.error("hours must be 1..168, daily limit must be 1..10000")
    except (sqlite3.Error, OSError):
        parser.error("check private database and permissions")


if __name__ == "__main__":
    main()
