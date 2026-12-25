"""Generate local compose secrets once without replacing existing settings."""

import os
import secrets
from pathlib import Path

keys = ["POSTGRES_PASSWORD", "API_KEY", "WORKER_KEY"]
path = Path(__file__).resolve().parents[1] / ".env"
if path.exists():
    raise SystemExit("Keeping existing .env")
with os.fdopen(os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), "w") as f:
    for name in keys:
        f.write(name + "=" + secrets.token_hex(24) + "\n")
print("Created local .env. Do not commit this file.")
