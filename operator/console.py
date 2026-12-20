"""Dafqora platform operator console; never mount on the public customer host."""
import hashlib
import json
import os
import secrets
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from uuid import UUID
from zoneinfo import ZoneInfo

import psycopg
import pyotp
from flask import Flask, abort, redirect, render_template, request, session, url_for
from flask_wtf.csrf import CSRFProtect
from psycopg.rows import dict_row
from psycopg.types.json import Jsonb
from werkzeug.security import check_password_hash

CAIRO = ZoneInfo("Africa/Cairo")
ATTEMPT_LIMIT = 5
ATTEMPT_WINDOW = timedelta(minutes=10)
SESSION_LIFETIME = timedelta(minutes=15)


def digest(value):
    return hashlib.sha256(value.encode("ascii")).hexdigest()


def public_state(row):
    if not row:
        return {"enabled": True, "plan": None, "expires_on": None}
    return {
        "enabled": row["enabled"],
        "plan": row["plan"],
        "expires_on": row["expires_on"].isoformat() if row["expires_on"] else None,
    }


def create_app(settings=None, database_url=None, secure_cookie=None):
    if settings is None:
        settings = json.loads(Path(os.environ["OPERATOR_CONFIG"]).read_text(encoding="utf-8"))
    database_url = database_url or os.environ["OPERATOR_DATABASE_URL"]
    if secure_cookie is None:
        secure_cookie = os.environ.get("OPERATOR_LOCAL_INSECURE_COOKIE") != "true"
    account = settings["account"]
    totp = pyotp.TOTP(settings["totp_seed"])
    if (not isinstance(account, str) or not 1 <= len(account) <= 100
            or len(settings["session_key"]) < 64
            or not settings["password_hash"].startswith("scrypt:")
            or len(totp.byte_secret()) < 20):
        raise RuntimeError("Invalid operator configuration. Use the setup command.")
    recovery_hashes = frozenset(settings["recovery_hashes"])

    app = Flask(__name__)
    app.config.update(
        SECRET_KEY=settings["session_key"],
        SESSION_COOKIE_NAME="__Host-dafqora-console" if secure_cookie else "dafqora-console-local",
        SESSION_COOKIE_SECURE=secure_cookie,
        SESSION_COOKIE_HTTPONLY=True,
        SESSION_COOKIE_SAMESITE="Strict",
        SESSION_COOKIE_PATH="/",
        PERMANENT_SESSION_LIFETIME=SESSION_LIFETIME,
        SESSION_REFRESH_EACH_REQUEST=False,
        MAX_CONTENT_LENGTH=8192,
    )
    CSRFProtect(app)

    def connect():
        return psycopg.connect(database_url, row_factory=dict_row, connect_timeout=5,
                               options="-c statement_timeout=5000")

    def active_digest():
        token = session.get("operator_session")
        if not token:
            return None
        key = digest(token)
        with connect() as conn:
            active = conn.execute(
                "SELECT 1 FROM public.operator_sessions WHERE digest=%s AND expires_at > now()", (key,)
            ).fetchone()
        if not active:
            session.clear()
            return None
        return key

    @app.after_request
    def headers(response):
        response.headers["Cache-Control"] = "no-store"
        response.headers["X-Content-Type-Options"] = "nosniff"
        response.headers["X-Frame-Options"] = "DENY"
        response.headers["Referrer-Policy"] = "no-referrer"
        response.headers["Content-Security-Policy"] = (
            "default-src 'none'; style-src 'self'; form-action 'self'; frame-ancestors 'none'; "
            "base-uri 'none'; img-src 'self'"
        )
        return response

    @app.errorhandler(400)
    @app.errorhandler(404)
    @app.errorhandler(413)
    def safe_error(error):
        return render_template("message.html", message="الطلب غير متاح. افتح اللوحة وحاول مرة تانية."), error.code

    @app.errorhandler(psycopg.Error)
    def unavailable(_):
        # Do not print the DSN, form inputs, seed, or recovery codes to logs.
        app.logger.warning("Operator database operation unavailable")
        return render_template("message.html", message="الاتصال غير متاح مؤقتًا. حاول مرة تانية."), 503

    @app.route("/login", methods=["GET", "POST"])
    def login():
        if request.method == "GET":
            if active_digest():
                return redirect(url_for("companies"))
            return render_template("login.html")
        now = datetime.now(timezone.utc)
        password = request.form.get("password", "")
        factor = request.form.get("factor", "").strip().upper()
        if len(password) > 256 or len(factor) > 64:
            return render_template("login.html", error="بيانات الدخول غير صحيحة."), 401
        previous = active_digest()
        with connect() as conn:
            conn.execute(
                """INSERT INTO public.operator_auth_state (principal)
                   VALUES (%s) ON CONFLICT DO NOTHING""", (account,))
            state = conn.execute(
                """SELECT * FROM public.operator_auth_state
                   WHERE principal=%s FOR UPDATE""", (account,)).fetchone()
            expired = state["window_start"] <= now - ATTEMPT_WINDOW
            attempts = 0 if expired else state["bad_attempts"]
            window_start = now if expired or attempts == 0 else state["window_start"]
            if attempts >= ATTEMPT_LIMIT:
                return (render_template("login.html", error="محاولات كتير. جرّب بعد عشر دقايق."),
                        429, {"Retry-After": str(max(1, int((window_start + ATTEMPT_WINDOW - now).total_seconds())))})
            accepted = False
            last_step = state["last_step"]
            if check_password_hash(settings["password_hash"], password):
                if len(factor) == 6 and factor.isascii() and factor.isdecimal():
                    # Use the library's verifier for each allowed time step.
                    # Store the accepted step in PostgreSQL under the same row lock.
                    for shift in (0, -1, 1):
                        when = now + timedelta(seconds=shift * totp.interval)
                        step = totp.timecode(when)
                        if step > last_step and totp.verify(factor, for_time=when):
                            accepted, last_step = True, step
                            break
                elif factor.isascii():
                    recovery = digest(factor)
                    if recovery in recovery_hashes:
                        res = conn.execute(
                            """INSERT INTO public.operator_used_recovery (digest)
                               VALUES (%s) ON CONFLICT DO NOTHING""", (recovery,))
                        accepted = res.rowcount == 1
            conn.execute(
                """UPDATE public.operator_auth_state
                   SET last_step=%s, bad_attempts=%s, window_start=%s WHERE principal=%s""",
                (last_step, 0 if accepted else attempts + 1, window_start, account))
            if not accepted:
                return render_template("login.html", error="بيانات الدخول غير صحيحة أو الكود اتستخدم قبل كده."), 401
            token = secrets.token_urlsafe(32)
            if previous:
                conn.execute("DELETE FROM public.operator_sessions WHERE digest=%s", (previous,))
            conn.execute("DELETE FROM public.operator_sessions WHERE expires_at <= now()")
            conn.execute(
                "INSERT INTO public.operator_sessions (digest, expires_at) VALUES (%s, %s)",
                (digest(token), now + SESSION_LIFETIME))
        session.clear()
        session.permanent = True
        session["operator_session"] = token
        return redirect(url_for("companies"), code=303)

    @app.post("/logout")
    def logout():
        key = active_digest()
        if key:
            with connect() as conn:
                conn.execute("DELETE FROM public.operator_sessions WHERE digest=%s", (key,))
        session.clear()
        return redirect(url_for("login"), code=303)

    @app.get("/")
    def companies():
        if not active_digest():
            return redirect(url_for("login"))
        term = request.args.get("q", "").strip()[:100]
        page = min(10000, max(1, request.args.get("page", 1, type=int) or 1))
        today = datetime.now(CAIRO).date()
        with connect() as conn:
            rows = conn.execute(
                """SELECT c.*, a.enabled, a.plan, a.expires_on
                   FROM public.operator_companies c
                   LEFT JOIN public.operator_company_access a ON a.tenant_id = c.id
                   WHERE (%s = '' OR strpos(lower(c.business_name_ar), lower(%s)) > 0
                                  OR strpos(lower(coalesce(c.business_name_en,'')), lower(%s)) > 0
                                  OR c.id::text = %s)
                   ORDER BY c.created_at DESC, c.id DESC LIMIT 26 OFFSET %s""",
                (term, term, term, term, 25 * (page - 1))).fetchall()
        return render_template("companies.html", members=rows[:25], has_next=len(rows) > 25,
                               term=term, page=page, today=today)

    @app.route("/companies/<uuid:tenant_id>", methods=["GET", "POST"])
    def company(tenant_id: UUID):
        if not active_digest():
            return redirect(url_for("login"), code=303)
        with connect() as conn:
            if request.method == "POST":
                # Serialize all console mutations, including the first policy insert.
                conn.execute("SELECT pg_advisory_xact_lock(1041644019)")
            target = conn.execute(
                "SELECT * FROM public.operator_companies WHERE id=%s", (tenant_id,)).fetchone()
            if not target:
                abort(404)
            prior = conn.execute(
                "SELECT * FROM public.operator_company_access WHERE tenant_id=%s", (tenant_id,)).fetchone()
            state = public_state(prior)
            if request.method == "POST":
                action = request.form.get("action")
                raw_date = request.form.get("expires_on", "").strip()
                plan = request.form.get("plan", "").strip()
                reason = request.form.get("reason", "").strip()
                try:
                    expiry = date.fromisoformat(raw_date) if raw_date else None
                except ValueError:
                    abort(400)
                if (target["status"] not in ("ACTIVE", "TRIAL") or action not in ("activate", "suspend")
                        or not 3 <= len(reason) <= 240 or len(plan) > 80
                        or (action == "activate" and expiry and expiry < datetime.now(CAIRO).date())):
                    abort(400)
                next_state = {"enabled": action == "activate", "plan": plan or None,
                              "expires_on": expiry.isoformat() if expiry else None}
                if next_state != state:
                    conn.execute(
                        """INSERT INTO public.operator_company_access (tenant_id, enabled, expires_on, plan)
                           VALUES (%s, %s, %s, %s)
                           ON CONFLICT (tenant_id) DO UPDATE SET enabled=excluded.enabled,
                           expires_on=excluded.expires_on, plan=excluded.plan, updated_at=now()""",
                        (tenant_id, next_state["enabled"], expiry, next_state["plan"]))
                    conn.execute(
                        """INSERT INTO public.operator_audit
                           (tenant_id, actor, before_state, after_state, reason) VALUES (%s,%s,%s,%s,%s)""",
                        (tenant_id, account, Jsonb(state), Jsonb(next_state), reason))
                return redirect(url_for("company", tenant_id=tenant_id, saved=1), code=303)
            events = conn.execute(
                """SELECT actor, before_state, after_state, reason, happened_at
                   FROM public.operator_audit WHERE tenant_id=%s ORDER BY id DESC LIMIT 25""",
                (tenant_id,)).fetchall()
        return render_template("company.html", target=target, state=state, events=events,
                               cairo=CAIRO, saved=request.args.get("saved") == "1")

    return app
