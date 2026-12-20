"""Operator HTTP and privilege acceptance against the embedded disposable PostgreSQL."""
import json
import re
import secrets
import sys
from datetime import datetime, timedelta
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from psycopg import errors
from werkzeug.security import generate_password_hash
import pyotp

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "operator"))
from console import CAIRO, create_app, digest  # noqa: E402


def run(base, operator_dsn, runtime_dsn, pg_admin):
    evidence = []

    def check(name, result):
        assert result, name
        evidence.append(name)
        print("PASS operator:", name, flush=True)

    def api(route, status=200, body=None, bearer=None):
        headers = {"Content-Type": "application/json"}
        if bearer:
            headers["Authorization"] = "Bearer " + bearer
        data = json.dumps(body).encode() if body is not None else None
        try:
            response = urlopen(Request(base + "/api/v1/" + route, data=data, headers=headers), timeout=12)
        except HTTPError as exc:
            response = exc
        with response:
            actual = response.status
            out = json.load(response)
        assert actual == status, (route, actual, out.get("error"))
        return out.get("data")

    def tenant(label):
        pw = secrets.token_urlsafe(26)
        email = f"operator-synthetic-{secrets.token_hex(6)}@example.test"
        reg = api("auth/register", 201, {"email": email, "password": pw, "fullName": label})
        return api("tenants", 201, {"businessNameAr": label}, reg["selectionToken"])

    def token(c, path):
        page = c.get(path)
        assert page.status_code == 200
        return re.search(r'name="csrf_token" value="([^"]+)"', page.get_data(as_text=True))[1]

    a, b = tenant("<b>Synthetic Alpha</b>"), tenant("Synthetic Beta")
    company = "/companies/" + a["activeTenant"]["tenantId"]
    seed, password = pyotp.random_base32(), secrets.token_urlsafe(30)
    recovery = secrets.token_hex(16).upper()
    conf = {"account": "Synthetic operator", "totp_seed": seed,
            "password_hash": generate_password_hash(password), "session_key": secrets.token_hex(48),
            "recovery_hashes": [digest(recovery)]}
    app = create_app(conf, operator_dsn, False)
    c = app.test_client()
    check("Anonymous company console and mutations require authentication",
          c.get("/").location.endswith("/login") and c.get(company).location.endswith("/login"))
    check("A customer bearer token cannot open the operator console",
          c.get("/", headers={"Authorization": "Bearer " + a["accessToken"]}).status_code == 302)
    check("Login without CSRF is rejected",
          c.post("/login", data={"password": password}).status_code == 400)
    form = token(c, "/login")
    check("Password alone does not create an operator session",
          c.post("/login", data={"csrf_token": form, "password": password}).status_code == 401)
    otp = pyotp.TOTP(seed).now()
    auth = dict(csrf_token=form, password=password, factor=otp)
    check("Authenticator code alone is insufficient",
          c.post("/login", data=auth | {"password": "wrong password"}).status_code == 401)
    check("Two factors sign in and company names are escaped",
          c.post("/login", data=auth).status_code == 303
          and "&lt;b&gt;Synthetic Alpha&lt;/b&gt;" in c.get("/").get_data(as_text=True))
    other = app.test_client()
    check("Accepted authenticator step cannot be used by another session",
          other.post("/login", data=auth | {"csrf_token": token(other, "/login")}).status_code == 401)
    form = token(c, company)
    post = {"csrf_token": form, "action": "suspend", "plan": "Distribution",
            "reason": "Synthetic pause", "expires_on": ""}
    check("Cross-site mutation missing its CSRF token is rejected",
          c.post(company, data=post | {"csrf_token": ""}).status_code == 400)
    check("Pause is recorded in the append-only audit log",
          c.post(company, data=post).status_code == 303
          and "Synthetic pause" in c.get(company).get_data(as_text=True))
    api("branches", 403, bearer=a["accessToken"])
    api("auth/refresh", 403, {"refreshToken": a["refreshToken"]})
    api("branches", bearer=b["accessToken"])
    check("Pause blocks live and refresh tokens only for the selected company", True)
    renewal = (datetime.now(CAIRO).date() + timedelta(days=30)).isoformat()
    check("Manual renewal restores the selected company",
          c.post(company, data=post | {"action": "activate", "reason": "Synthetic renewal",
                                       "expires_on": renewal}).status_code == 303)
    api("branches", bearer=a["accessToken"])
    expired = (datetime.now(CAIRO).date() - timedelta(days=1)).isoformat()
    with pg_admin() as cn:
        cn.execute("UPDATE public.operator_company_access SET expires_on=%s WHERE tenant_id=%s",
                   (expired, a["activeTenant"]["tenantId"]))
    api("branches", 403, bearer=a["accessToken"])
    api("auth/refresh", 403, {"refreshToken": a["refreshToken"]})
    check("Expired access is enforced without a scheduled task", True)
    cookie = c.get_cookie("dafqora-console-local").value
    check("Logout revokes the server-side session", c.post("/logout", data={"csrf_token": form}).status_code == 303)
    stolen = app.test_client()
    stolen.set_cookie("dafqora-console-local", cookie)
    check("Reusing an old cookie after logout fails", stolen.get("/").status_code == 302)
    rec_form = token(other, "/login")
    rec = {"password": password, "factor": recovery, "csrf_token": rec_form}
    check("Recovery code works once with the password",
          other.post("/login", data=rec).status_code == 303)
    check("Used recovery code cannot sign in again",
          c.post("/login", data=rec | {"csrf_token": token(c, "/login")}).status_code == 401)

    for _ in range(4):
        form = token(c, "/login")
        c.post("/login", data={"password": "incorrect", "factor": "223390", "csrf_token": form})
    fresh_app = create_app(conf, operator_dsn, False)
    fresh = fresh_app.test_client()
    check("Login attempt limit persists across a console restart",
          fresh.post("/login", data={"csrf_token": token(fresh, "/login"),
                     "password": "incorrect", "factor": "223390"}).status_code == 429)

    import psycopg
    for dsn, statement, name in [
        (runtime_dsn, "SELECT * FROM public.operator_company_access", "Customer database role cannot read operator policies"),
        (runtime_dsn, "SELECT * FROM public.operator_sessions", "Customer database role cannot read operator sessions"),
        (runtime_dsn, "SELECT * FROM public.operator_companies", "Customer database role cannot list other companies"),
        (runtime_dsn, "UPDATE public.operator_company_access SET enabled=true", "Customer database role cannot alter access policies"),
        (operator_dsn, "SELECT * FROM public.users", "Operator database role cannot read users"),
        (operator_dsn, "SELECT * FROM public.products", "Operator database role cannot read inventory"),
        (operator_dsn, "DELETE FROM public.operator_audit", "Operator database role cannot erase the audit trail"),
    ]:
        try:
            with psycopg.connect(dsn) as cn:
                cn.execute(statement)
        except errors.InsufficientPrivilege:
            check(name, True)
        else:
            check(name, False)
    import os
    if os.environ.get("DAFQORA_TEST_OPERATOR_BROWSER") == "1":
        import threading
        import subprocess
        from waitress import create_server
        new_recovery = secrets.token_hex(16).upper()
        new_app = create_app(conf | {"account":"Browser operator",
                                    "recovery_hashes":[digest(new_recovery)]}, operator_dsn, False)
        server = create_server(new_app, host="127.0.0.1", port=0)
        thread = threading.Thread(target=server.run, daemon=True)
        thread.start()
        try:
            result = subprocess.run(["node", str(Path(__file__).with_name("operator_browser.cjs"))],
                timeout=90, env=os.environ | {
                    "DAFQORA_QA_OPERATOR_BASE": "http://127.0.0.1:" + server.effective_port,
                    "DAFQORA_QA_OPERATOR_PASSWORD": password,
                    "DAFQORA_QA_OPERATOR_RECOVERY": new_recovery,
                })
            check("Mobile Chromium operator journey", result.returncode == 0)
        finally:
            server.close()
    return evidence
