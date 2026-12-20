# Dafqora operator console

This is a separate, private application for the platform operator, not a
customer workspace. It lists company names, controls access and records
manual plan labels and expiry dates. It cannot read users, sales, inventory,
or financial records through its database role. Companies already present
remain active unless a policy is set. It does not collect payments, auto-charge,
verify transfers or create subscriptions from a payment provider.

## Local evaluation on an isolated copy

1. Back up the database, use a disposable copy first, and apply V18 by starting
   the updated backend against it. Do not change an existing volume until the
   upgrade and restore have both been rehearsed.
2. In the updated repository, create a separate private directory for setup
   outside the source checkout. Install Python 3.12 and the pinned
   `operator/requirements.txt` in a virtual environment. Start the interactive
   setup, passing a path in your private directory:

   ```shell
   python operator/setup_console.py /private/path/operator-secrets.json
   ```

   The password is typed privately. Add the generated key to your authenticator
   as a time-based account. Save the recovery codes offline. The console
   verifies the password **and** a six-digit code or a one-use recovery code.
   Do not send the setup key, credential file, codes or passwords in chat.
3. As the database administrator, create a scoped PostgreSQL login in the same
   database. In an interactive `psql` session:

   ```sql
   CREATE ROLE businessos_operator LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE;
   \password businessos_operator
   ```

   Then run [operator-grants.sql](../infra/operator-grants.sql) as database admin.
   Neither the tenant API nor the console should run as the migration identity.
   For a local Docker database the database name is `businessos_dev` and the
   Compose database hostname is `postgres`. Use a different database password
   from the platform login password.

4. Supply `DAFQORA_OPERATOR_CONFIG_FILE` (absolute private file path) and
   `OPERATOR_DATABASE_URL` (the scoped role's PostgreSQL connection string)
   from your local secrets configuration, not a source file or shell history.
   On Linux, set `DAFQORA_OPERATOR_UID` and `DAFQORA_OPERATOR_GID` to the owner
   of the private mounted configuration so it can remain mode 0600.
   Run:

   ```sh
   docker compose -f compose.yml -f compose.operator.yml up -d --build operator
   ```

   Open [http://127.0.0.1:8097/](http://127.0.0.1:8097/). The normal customer
   app remains on 8096; neither app is published to the internet by this setup.

## How to use it

- Search by Arabic name, English name, or company UUID and open the company.
- Specify the plan label and expiry date, then enter the reason and choose
  **Activate / Renew**. The expiry is inclusive in Cairo time. If left blank,
  there is no automatic expiry.
- Choose **Suspend access** to stop authenticated transactions and token
  renewal for that company without deleting data. A request already processing
  before suspension is not rolled back. The approval/existing-subscription
  policy is separate from account registration; new companies do not wait for
  approval by default.
- Re-enter a future date when renewing an expired company. Archived or
  suspended accounts from the base system cannot be silently reopened here.
- Review recent changes in the company log. The operator role cannot delete
  audit rows. Log out after making changes.

## Production gate

Do not expose the loopback Compose override publicly. Only use the console
on a private VPN or restricted origin with HTTPS, secure cookies and a
trusted firewall/proxy access policy. Keep it off the public customer domain.
Use a separate scoped database login with TLS, disable the local insecure-cookie
override, keep credentials in secret storage, and rehearse backup/restore and
operator recovery. Console sessions expire after 15 minutes and logout
invalidates them in PostgreSQL.

If the authenticator setup key or recovery material is disclosed, stop access
to the console, regenerate the entire config with a new password, key, recovery
codes and session secret, and clear existing operator sessions and the old
account's authentication state as database administrator before returning it
to service. Do not clear the audit log.

## Testing

Run the Java regression suite and the existing disposable smoke launcher
with `--operator-checks --finance`, using the dependencies in
`operator/requirements.txt`. Never point the smoke checks at a customer database.
