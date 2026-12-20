"""Interactive setup. Never send or commit the generated secrets."""
import argparse
import getpass
import hashlib
import json
import os
import secrets
from pathlib import Path

import pyotp
from werkzeug.security import generate_password_hash


def main():
    arg = argparse.ArgumentParser()
    arg.add_argument("destination", type=Path)
    path = arg.parse_args().destination
    if path.exists():
        arg.error("Destination already exists. For rotation, write a distinct private file.")
    account = input("Operator account label: ").strip()
    if not 1 <= len(account) <= 100:
        arg.error("Account label is required (max 100 characters).")
    password = getpass.getpass("New operator password (16+ characters): ")
    if not 16 <= len(password) <= 256 or password != getpass.getpass("Repeat password: "):
        arg.error("Passwords must match and contain 16–256 characters.")
    seed = pyotp.random_base32()
    recovery = [secrets.token_hex(16).upper() for _ in range(8)]
    contents = {
        "account": account, "password_hash": generate_password_hash(password),
        "totp_seed": seed, "session_key": secrets.token_hex(48),
        "recovery_hashes": [hashlib.sha256(c.encode("ascii")).hexdigest() for c in recovery],
    }
    with os.fdopen(os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), "w") as f:
        json.dump(contents, f)
    print("Set up a time-based authenticator entry named Dafqora Operator.")
    print("Setup key (keep private):", seed)
    print("One-time recovery codes (save privately; cannot be redisplayed):")
    print("\n".join(recovery))


if __name__ == "__main__":
    main()
