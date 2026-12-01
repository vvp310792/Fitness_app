"""PC HTTPS sync mirror and lossless JSON / nutrient-row CSV export."""
from __future__ import annotations

import base64
import csv
import io
import json
import os
import sqlite3
import ssl
from pathlib import Path
from urllib.parse import urlsplit

import httpx

from .catalog import canonical_json


def write_private(path: str | Path, content: str):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    # Never overwrite an existing export or diagnostic without an explicit new name.
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8", newline="") as stream:
        stream.write(content)


def read_token(path: Path):
    if path.stat().st_size > 20000:
        raise ValueError("token file is too large")
    if os.name != "nt" and path.stat().st_mode & 0o077:
        raise ValueError("token file must have mode 0600")
    token = path.read_text(encoding="utf-8").strip()
    if token.startswith("{"):
        token = json.loads(token).get("idToken", "")
    if not isinstance(token, str) or token.count(".") != 2 or len(token) > 16000:
        raise ValueError("expected a Firebase ID token, not an OAuth or service-account credential")
    return token


def token_owner_after_server_verification(token):
    # This is a namespace selector, NOT local authentication. It is used only after
    # the configured HTTPS server has independently verified this exact ID token.
    payload = token.split(".")[1]
    claims = json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
    if claims.get("aud") != "fitness-app-b0d75" or claims.get("iss") != "https://securetoken.google.com/fitness-app-b0d75":
        raise ValueError("unexpected token project")
    uid = claims.get("sub")
    if not isinstance(uid, str) or not uid or len(uid) > 128:
        raise ValueError("missing token owner")
    return uid


class Mirror:
    def __init__(self, path: str | Path):
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
        self.db = sqlite3.connect(self.path)
        if os.name != "nt":
            os.chmod(self.path, 0o600)
        self.db.row_factory = sqlite3.Row
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.executescript("""
          CREATE TABLE IF NOT EXISTS meta(key TEXT PRIMARY KEY,value TEXT NOT NULL);
          CREATE TABLE IF NOT EXISTS records(kind TEXT NOT NULL,id TEXT NOT NULL,revision INTEGER NOT NULL,
              deleted INTEGER NOT NULL,payload TEXT NOT NULL,PRIMARY KEY(kind,id));
          CREATE TABLE IF NOT EXISTS receipts(mutation_id TEXT PRIMARY KEY,result TEXT NOT NULL);
        """)

    def bind(self, url, owner):
        identity = canonical_json({"url": url, "owner": owner})
        previous = self.db.execute("SELECT value FROM meta WHERE key='identity'").fetchone()
        if previous and previous["value"] != identity:
            raise ValueError("mirror belongs to a different server/account; use a separate mirror path")
        self.db.execute("INSERT OR IGNORE INTO meta VALUES('identity',?)", (identity,))
        self.db.commit()

    @property
    def cursor(self):
        row = self.db.execute("SELECT value FROM meta WHERE key='cursor'").fetchone()
        return int(row[0]) if row else 0

    def apply(self, response):
        with self.db:
            for outcome in response["applied"] + response["conflicts"]:
                self.db.execute("INSERT OR IGNORE INTO receipts VALUES(?,?)", (outcome["mutationId"], canonical_json(outcome)))
            records = response["changes"] + [o["record"] for o in response["applied"] if o.get("record")]
            for record in records:
                self.db.execute("""INSERT INTO records VALUES(?,?,?,?,?) ON CONFLICT(kind,id) DO UPDATE SET
                    revision=excluded.revision,deleted=excluded.deleted,payload=excluded.payload
                    WHERE excluded.revision>records.revision""", (record["kind"], record["id"], record["revision"],
                    int(record["deleted"]), canonical_json(record["payload"])))
            self.db.execute("INSERT OR REPLACE INTO meta VALUES('cursor',?)", (str(response["cursor"]),))

    def export(self):
        return [{"kind": r["kind"], "id": r["id"], "revision": r["revision"], "deleted": bool(r["deleted"]),
                 "payload": json.loads(r["payload"])} for r in self.db.execute("SELECT * FROM records ORDER BY kind,id")]

    def close(self):
        self.db.close()


def sync_pc(url, token_file, mirror_path, device_id, mutations=None, ca_file=None):
    parsed = urlsplit(url)
    if parsed.scheme != "https" or not parsed.hostname or parsed.username or parsed.password or parsed.query or parsed.fragment:
        raise ValueError("the PC client requires an HTTPS base URL without credentials/query")
    url = url.rstrip("/")
    token = read_token(Path(token_file))
    context = ssl.create_default_context(cafile=ca_file)
    mirror = Mirror(mirror_path)
    pages, applied, conflicts = 0, [], []
    try:
        with httpx.Client(verify=context, timeout=45, trust_env=False, follow_redirects=False,
                          headers={"Authorization": "Bearer " + token}) as client:
            # A successful protected request establishes that the server verified this token.
            response = client.get(url + "/v1/catalog/status")
            if response.status_code != 200:
                raise ValueError("authentication/catalog request failed (HTTP " + str(response.status_code) + ")")
            owner = token_owner_after_server_verification(token)
            mirror.bind(url, owner)
            pending = list(mutations or [])
            while True:
                response = client.post(url + "/v1/sync", json={"deviceId": device_id, "cursor": mirror.cursor, "mutations": pending[:2]})
                if response.status_code != 200:
                    raise ValueError("sync failed (HTTP " + str(response.status_code) + "); retain the original mutation file for retry")
                value = response.json()
                mirror.apply(value)
                applied.extend(value["applied"])
                conflicts.extend(value["conflicts"])
                pages += 1
                pending = pending[2:]
                if not value["hasMore"] and not pending:
                    break
                if pages >= 10000:
                    raise ValueError("sync page safety limit reached; rerun to continue from saved cursor")
            return {"pages": pages, "cursor": mirror.cursor, "applied": applied, "conflicts": conflicts,
                    "recordCount": len(mirror.export())}
    finally:
        mirror.close()


def safe_csv_cell(value):
    """Excel interprets some text prefixes as formulas even in quoted CSV cells."""
    if isinstance(value, str) and (value.startswith(("\t", "\r", "\n")) or value.lstrip(" \t\r\n").startswith(("=", "+", "-", "@"))):
        return "'" + value
    return value


def export_csv(records):
    output = io.StringIO(newline="")
    writer = csv.writer(output)
    writer.writerow(["date", "time", "mealId", "title", "itemId", "item", "sourceType", "quantity", "basisQuantity", "basisUnit",
                     "nutrientId", "unit", "amountPerBasis", "consumedAmount", "source", "sourceVersion", "estimated"])
    for record in records:
        if record["kind"] != "meal" or record["deleted"]:
            continue
        meal = record["payload"]
        if meal.get("status") != "confirmed":
            continue
        for item in meal.get("items", []):
            for nutrient in item.get("nutrients", []):
                amount = nutrient.get("amount")
                consumed = None if amount is None else amount * item["quantity"] / item["basisQuantity"]
                writer.writerow([safe_csv_cell(value) for value in [meal["date"], meal["time"], record["id"], meal.get("title", ""), item["id"], item["name"],
                                 item.get("sourceType", "food"), item["quantity"], item["basisQuantity"], item["basisUnit"],
                                 nutrient["id"], nutrient["unit"], amount, consumed, nutrient["source"], nutrient["sourceVersion"],
                                 item.get("estimated", False) or nutrient.get("estimated", False)]])
    return output.getvalue()
