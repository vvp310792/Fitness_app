"""Owner-scoped CAS synchronization and immutable request receipts."""
from __future__ import annotations

import hashlib
import json
import sqlite3
from contextlib import contextmanager
from pathlib import Path

from .catalog import canonical_json


class IdentityReuse(ValueError):
    pass


class InvalidCursor(ValueError):
    pass


SCHEMA = """
CREATE TABLE IF NOT EXISTS diary_meta (key TEXT PRIMARY KEY,value TEXT NOT NULL);
INSERT OR IGNORE INTO diary_meta VALUES('schemaVersion','1');
CREATE TABLE IF NOT EXISTS owner_state (owner TEXT PRIMARY KEY,last_seq INTEGER NOT NULL DEFAULT 0);
CREATE TABLE IF NOT EXISTS records (
 owner TEXT NOT NULL,kind TEXT NOT NULL,id TEXT NOT NULL,revision INTEGER NOT NULL,
 deleted INTEGER NOT NULL,payload TEXT NOT NULL,change_seq INTEGER NOT NULL,
 PRIMARY KEY(owner,kind,id)
);
CREATE INDEX IF NOT EXISTS records_changes ON records(owner,change_seq);
CREATE TABLE IF NOT EXISTS mutations (
 owner TEXT NOT NULL,mutation_id TEXT NOT NULL,input_sha256 TEXT NOT NULL,
 result TEXT NOT NULL,device_id TEXT NOT NULL,
 created_at TEXT NOT NULL DEFAULT(strftime('%Y-%m-%dT%H:%M:%fZ','now')),
 PRIMARY KEY(owner,mutation_id)
);
CREATE TABLE IF NOT EXISTS recognition_receipts (
 owner TEXT NOT NULL,request_id TEXT NOT NULL,input_sha256 TEXT NOT NULL,result TEXT NOT NULL,
 created_at TEXT NOT NULL DEFAULT(strftime('%Y-%m-%dT%H:%M:%fZ','now')),
 PRIMARY KEY(owner,request_id)
);
CREATE TABLE IF NOT EXISTS archive_receipts (
 owner TEXT NOT NULL,photo_id TEXT NOT NULL,sha256 TEXT NOT NULL,path TEXT NOT NULL,
 created_at TEXT NOT NULL DEFAULT(strftime('%Y-%m-%dT%H:%M:%fZ','now')),
 PRIMARY KEY(owner,photo_id)
);
"""


class Diary:
    def __init__(self, path: str | Path):
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, exist_ok=True)
        with self.connect() as db:
            db.executescript(SCHEMA)
            if db.execute("SELECT value FROM diary_meta WHERE key='schemaVersion'").fetchone()[0] != "1":
                raise RuntimeError("unsupported diary schema")

    @contextmanager
    def connect(self):
        db = sqlite3.connect(self.path, timeout=30)
        db.row_factory = sqlite3.Row
        db.execute("PRAGMA journal_mode=WAL")
        db.execute("PRAGMA foreign_keys=ON")
        try:
            yield db
            db.commit()
        except BaseException:
            db.rollback()
            raise
        finally:
            db.close()

    @staticmethod
    def _record(row):
        if row is None:
            return None
        return {"kind": row["kind"], "id": row["id"], "revision": row["revision"],
                "deleted": bool(row["deleted"]), "payload": json.loads(row["payload"])}

    def sync(self, owner: str, device_id: str, cursor: int, mutations: list[dict], page_size: int = 200):
        page_size = min(max(page_size, 1), 200)
        applied, conflicts = [], []
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            db.execute("INSERT OR IGNORE INTO owner_state(owner) VALUES(?)", (owner,))
            latest = db.execute("SELECT last_seq FROM owner_state WHERE owner=?", (owner,)).fetchone()[0]
            if cursor > latest:
                raise InvalidCursor("cursor is ahead of this owner's history")
            for mutation in mutations:
                raw = canonical_json(mutation)
                if len(raw.encode("utf-8")) > 2 * 1024 * 1024:
                    raise ValueError("mutation snapshot too large")
                digest = hashlib.sha256(raw.encode("utf-8")).hexdigest()
                receipt = db.execute("SELECT input_sha256,result FROM mutations WHERE owner=? AND mutation_id=?",
                                     (owner, mutation["mutationId"])).fetchone()
                if receipt is not None:
                    if receipt["input_sha256"] != digest:
                        raise IdentityReuse("mutation ID has already been used for a different request")
                    outcome = json.loads(receipt["result"])
                else:
                    current = db.execute("SELECT * FROM records WHERE owner=? AND kind=? AND id=?",
                                         (owner, mutation["kind"], mutation["id"])).fetchone()
                    revision = current["revision"] if current else 0
                    if revision != mutation["baseRevision"]:
                        outcome = {"conflict": True, "record": self._record(current)}
                    else:
                        latest += 1
                        db.execute("""INSERT INTO records(owner,kind,id,revision,deleted,payload,change_seq)
                            VALUES(?,?,?,?,?,?,?) ON CONFLICT(owner,kind,id) DO UPDATE SET
                            revision=excluded.revision,deleted=excluded.deleted,payload=excluded.payload,change_seq=excluded.change_seq""",
                            (owner, mutation["kind"], mutation["id"], revision + 1, int(mutation["deleted"]),
                             canonical_json(mutation["payload"]), latest))
                        outcome = {"conflict": False, "record": {"kind": mutation["kind"], "id": mutation["id"],
                                   "revision": revision + 1, "deleted": mutation["deleted"], "payload": mutation["payload"]}}
                    db.execute("INSERT INTO mutations(owner,mutation_id,input_sha256,result,device_id) VALUES(?,?,?,?,?)",
                               (owner, mutation["mutationId"], digest, canonical_json(outcome), device_id))
                destination = conflicts if outcome["conflict"] else applied
                destination.append({"mutationId": mutation["mutationId"], "record": outcome["record"]})
            db.execute("UPDATE owner_state SET last_seq=? WHERE owner=?", (latest, owner))
            changes = db.execute("SELECT * FROM records WHERE owner=? AND change_seq>? ORDER BY change_seq LIMIT ?",
                                 (owner, cursor, page_size + 1)).fetchall()
            page, page_bytes = [], 0
            for row in changes[:page_size]:
                size = len(canonical_json(self._record(row)).encode("utf-8"))
                if page and page_bytes + size > 2 * 1024 * 1024:
                    break
                page.append(row)
                page_bytes += size
            has_more = len(changes) > len(page)
            next_cursor = page[-1]["change_seq"] if has_more else latest
            return {"cursor": next_cursor, "hasMore": has_more, "applied": applied, "conflicts": conflicts,
                    "changes": [self._record(row) for row in page]}

    def recognition(self, owner, request_id, input_hash):
        with self.connect() as db:
            receipt = db.execute("SELECT input_sha256,result FROM recognition_receipts WHERE owner=? AND request_id=?",
                                 (owner, request_id)).fetchone()
            if receipt is None:
                return None
            if receipt["input_sha256"] != input_hash:
                raise IdentityReuse("recognition ID has already been used for a different input")
            return json.loads(receipt["result"])

    def save_recognition(self, owner, request_id, input_hash, result):
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            receipt = db.execute("SELECT input_sha256,result FROM recognition_receipts WHERE owner=? AND request_id=?",
                                 (owner, request_id)).fetchone()
            if receipt:
                if receipt["input_sha256"] != input_hash:
                    raise IdentityReuse("recognition ID has already been used for a different input")
                return json.loads(receipt["result"])
            db.execute("INSERT INTO recognition_receipts(owner,request_id,input_sha256,result) VALUES(?,?,?,?)",
                       (owner, request_id, input_hash, canonical_json(result)))
        return result

    def archive(self, owner, photo_id, sha256):
        with self.connect() as db:
            row = db.execute("SELECT * FROM archive_receipts WHERE owner=? AND photo_id=?", (owner, photo_id)).fetchone()
            if row and row["sha256"] != sha256:
                raise IdentityReuse("photo ID has already been used for a different file")
            return row["path"] if row else None

    def save_archive(self, owner, photo_id, sha256, path):
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute("SELECT * FROM archive_receipts WHERE owner=? AND photo_id=?", (owner, photo_id)).fetchone()
            if row:
                if row["sha256"] != sha256 or row["path"] != path:
                    raise IdentityReuse("photo ID has already been used")
                return
            db.execute("INSERT INTO archive_receipts(owner,photo_id,sha256,path) VALUES(?,?,?,?)",
                       (owner, photo_id, sha256, path))

    def export(self, owner):
        with self.connect() as db:
            return [self._record(r) for r in db.execute("SELECT * FROM records WHERE owner=? ORDER BY kind,id", (owner,))]

    def backup(self, destination: str | Path):
        """SQLite's online backup API captures WAL consistently; never copy only .db."""
        dest = Path(destination)
        if dest.exists():
            raise FileExistsError("backup destination already exists")
        dest.parent.mkdir(parents=True, exist_ok=True)
        with self.connect() as source, sqlite3.connect(dest) as target:
            source.backup(target)
            if target.execute("PRAGMA quick_check").fetchone()[0] != "ok":
                raise RuntimeError("backup integrity check failed")
