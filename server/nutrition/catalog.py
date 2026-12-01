"""Immutable nutrition sources and searchable food snapshots.

Amounts are never manufactured. Every raw nutrient observation remains queryable;
the API selects one expression per canonical quantity instead of adding totals to
components (notably Atwater energy and vitamin equivalents).
"""
from __future__ import annotations

import hashlib
import json
import math
import re
import sqlite3
from contextlib import contextmanager
from pathlib import Path
from typing import Iterator

# Verified against nutrient.csv in official FoodData Central SR Legacy 2018-04.
# Different vitamin forms and carbohydrate definitions deliberately remain distinct.
USDA_CANONICAL = {
    1003: "protein_g", 1004: "fat_g", 1005: "carbohydrate_g", 1008: "energy_kcal",
    2047: "energy_kcal", 2048: "energy_kcal", 1009: "starch_g", 1079: "fiber_g",
    1063: "sugars_g", 2000: "sugars_g", 1258: "saturated_fat_g",
    1292: "monounsaturated_fat_g", 1293: "polyunsaturated_fat_g", 1253: "cholesterol_mg",
    1087: "calcium_mg", 1089: "iron_mg", 1090: "magnesium_mg", 1091: "phosphorus_mg",
    1092: "potassium_mg", 1093: "sodium_mg", 1095: "zinc_mg", 1098: "copper_mg",
    1101: "manganese_mg", 1103: "selenium_ug", 1100: "iodine_ug",
    1106: "vitamin_a_rae_ug", 1162: "vitamin_c_mg", 1114: "vitamin_d_ug",
    1109: "vitamin_e_mg", 1185: "vitamin_k_ug", 1165: "thiamin_mg",
    1166: "riboflavin_mg", 1167: "niacin_mg", 1170: "pantothenic_acid_mg",
    1175: "vitamin_b6_mg", 1176: "biotin_ug", 1190: "folate_dfe_ug",
    1177: "folate_total_ug", 1186: "folic_acid_ug", 1178: "vitamin_b12_ug",
    1180: "choline_mg",
}
USDA_PREFERENCE = {2048: 0, 2047: 1, 1008: 2, 2000: 0, 1063: 1}

# OFF *_100g values are normalized grams for ALL mass nutrients, regardless of
# *_unit (which belongs to the contributor's *_value). Official schema:
# https://openfoodfacts.github.io/documentation/docs/Product-Opener/schemas/schemas/product/
OFF_CANONICAL = {
    "energy-kcal": ("energy_kcal", "kcal", 1),
    "proteins": ("protein_g", "g", 1), "fat": ("fat_g", "g", 1),
    "carbohydrates-total": ("carbohydrate_g", "g", 1),
    "carbohydrates": ("available_carbohydrate_g", "g", 1),
    "fiber": ("fiber_g", "g", 1), "sugars": ("sugars_g", "g", 1),
    "starch": ("starch_g", "g", 1), "saturated-fat": ("saturated_fat_g", "g", 1),
    "monounsaturated-fat": ("monounsaturated_fat_g", "g", 1),
    "polyunsaturated-fat": ("polyunsaturated_fat_g", "g", 1),
    "cholesterol": ("cholesterol_mg", "mg", 1000), "calcium": ("calcium_mg", "mg", 1000),
    "iron": ("iron_mg", "mg", 1000), "magnesium": ("magnesium_mg", "mg", 1000),
    "phosphorus": ("phosphorus_mg", "mg", 1000), "potassium": ("potassium_mg", "mg", 1000),
    "sodium": ("sodium_mg", "mg", 1000), "zinc": ("zinc_mg", "mg", 1000),
    "copper": ("copper_mg", "mg", 1000), "manganese": ("manganese_mg", "mg", 1000),
    "selenium": ("selenium_ug", "ug", 1000000), "iodine": ("iodine_ug", "ug", 1000000),
    # OFF "vitamin-a" does not state RAE, so it must not become vitamin_a_rae_ug.
    "vitamin-c": ("vitamin_c_mg", "mg", 1000), "vitamin-d": ("vitamin_d_ug", "ug", 1000000),
    "vitamin-e": ("vitamin_e_mg", "mg", 1000), "vitamin-k": ("vitamin_k_ug", "ug", 1000000),
    "vitamin-b1": ("thiamin_mg", "mg", 1000), "vitamin-b2": ("riboflavin_mg", "mg", 1000),
    "vitamin-pp": ("niacin_mg", "mg", 1000), "pantothenic-acid": ("pantothenic_acid_mg", "mg", 1000),
    "vitamin-b6": ("vitamin_b6_mg", "mg", 1000), "biotin": ("biotin_ug", "ug", 1000000),
    "vitamin-b9": ("folate_total_ug", "ug", 1000000),
    "vitamin-b12": ("vitamin_b12_ug", "ug", 1000000), "choline": ("choline_mg", "mg", 1000),
}


def canonical_json(value) -> str:
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False)


def file_sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as stream:
        for data in iter(lambda: stream.read(1024 * 1024), b""):
            h.update(data)
    return h.hexdigest()


def finite_amount(value):
    if value is None or value == "" or isinstance(value, bool):
        return None
    try:
        number = float(value)
    except (ValueError, TypeError):
        return None
    return number if math.isfinite(number) and number >= 0 else None


def canonical_unit(unit: str) -> str:
    return {"G": "g", "MG": "mg", "UG": "ug", "µg": "ug", "μg": "ug", "KCAL": "kcal"}.get(unit, unit)


SCHEMA = """
CREATE TABLE IF NOT EXISTS catalog_meta (key TEXT PRIMARY KEY, value TEXT NOT NULL);
INSERT OR IGNORE INTO catalog_meta VALUES ('schemaVersion','1');
CREATE TABLE IF NOT EXISTS source_editions (
 edition INTEGER PRIMARY KEY, source TEXT NOT NULL, version TEXT NOT NULL,
 source_url TEXT NOT NULL, license TEXT NOT NULL, sha256 TEXT NOT NULL,
 imported_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
 priority INTEGER NOT NULL DEFAULT 0, status TEXT NOT NULL CHECK(status IN ('building','ready','failed')),
 food_count INTEGER NOT NULL DEFAULT 0, observation_count INTEGER NOT NULL DEFAULT 0,
 issues_json TEXT NOT NULL DEFAULT '{}', UNIQUE(source,version)
);
CREATE TABLE IF NOT EXISTS foods (
 id TEXT PRIMARY KEY, edition INTEGER NOT NULL REFERENCES source_editions(edition),
 native_id TEXT NOT NULL, name TEXT NOT NULL, data_type TEXT NOT NULL DEFAULT '',
 brand TEXT NOT NULL DEFAULT '', barcode TEXT NOT NULL DEFAULT '',
 basis_quantity REAL NOT NULL DEFAULT 100, basis_unit TEXT NOT NULL DEFAULT 'g',
 search_text TEXT NOT NULL DEFAULT '', raw_json TEXT NOT NULL, UNIQUE(edition,native_id)
);
CREATE INDEX IF NOT EXISTS foods_native ON foods(native_id,edition);
CREATE INDEX IF NOT EXISTS foods_barcode ON foods(barcode);
CREATE INDEX IF NOT EXISTS foods_edition ON foods(edition,data_type);
CREATE TABLE IF NOT EXISTS nutrient_definitions (
 edition INTEGER NOT NULL REFERENCES source_editions(edition), native_id TEXT NOT NULL,
 canonical_id TEXT NOT NULL, name TEXT NOT NULL, unit TEXT NOT NULL,
 priority INTEGER NOT NULL DEFAULT 0, raw_json TEXT NOT NULL,
 PRIMARY KEY(edition,native_id)
);
CREATE TABLE IF NOT EXISTS observations (
 food_id TEXT NOT NULL REFERENCES foods(id), native_id TEXT NOT NULL,
 observation_id TEXT NOT NULL, amount REAL, raw_json TEXT NOT NULL,
 PRIMARY KEY(food_id,observation_id)
);
CREATE INDEX IF NOT EXISTS observations_food ON observations(food_id);
CREATE TABLE IF NOT EXISTS portions (
 food_id TEXT NOT NULL REFERENCES foods(id), native_id TEXT NOT NULL,
 amount REAL, unit TEXT, description TEXT, gram_weight REAL, raw_json TEXT NOT NULL,
 PRIMARY KEY(food_id,native_id)
);
CREATE TABLE IF NOT EXISTS source_quarantine (
 edition INTEGER NOT NULL REFERENCES source_editions(edition), row_number INTEGER NOT NULL,
 native_id TEXT NOT NULL, reason TEXT NOT NULL, raw_json TEXT NOT NULL,
 PRIMARY KEY(edition,row_number)
);
CREATE VIRTUAL TABLE IF NOT EXISTS foods_fts USING fts5(name, brand, search_text, content='foods', content_rowid='rowid', tokenize='unicode61 remove_diacritics 2');
"""


class Catalog:
    def __init__(self, path: str | Path):
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, exist_ok=True)
        with self.connect() as db:
            # Reopening an existing catalogue must stay read-only. A complete
            # source import holds a write transaction for minutes; even INSERT
            # OR IGNORE during API startup would otherwise wait on that writer.
            initialized = db.execute(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='catalog_meta'"
            ).fetchone()
            if initialized is None:
                db.executescript(SCHEMA)
            version = db.execute("SELECT value FROM catalog_meta WHERE key='schemaVersion'").fetchone()
            if version is None or version[0] != "1":
                raise RuntimeError("unsupported catalog schema")

    @contextmanager
    def connect(self) -> Iterator[sqlite3.Connection]:
        db = sqlite3.connect(self.path, timeout=30)
        db.row_factory = sqlite3.Row
        db.execute("PRAGMA foreign_keys=ON")
        db.execute("PRAGMA journal_mode=WAL")
        try:
            yield db
            db.commit()
        except BaseException:
            db.rollback()
            raise
        finally:
            db.close()

    def status(self):
        with self.connect() as db:
            rows = db.execute("SELECT * FROM source_editions ORDER BY edition").fetchall()
            return {"sources": [{"source": r["source"], "version": r["version"],
                                 "foodCount": r["food_count"], "license": r["license"],
                                 "sha256": r["sha256"], "status": r["status"],
                                 "sourceUrl": r["source_url"], "issues": json.loads(r["issues_json"])} for r in rows]}

    def _food(self, db, row):
        obs = db.execute("""SELECT o.*,d.canonical_id,d.name,d.unit,d.priority
            FROM observations o JOIN nutrient_definitions d ON d.edition=? AND d.native_id=o.native_id
            WHERE o.food_id=? ORDER BY d.priority,o.observation_id""", (row["edition"], row["id"])).fetchall()
        selected = {}
        for nutrient in obs:
            # Archived/non-quantitative descriptors remain in the source tables.
            if "DO NOT USE" in nutrient["name"]:
                continue
            key = nutrient["canonical_id"]
            if key not in selected or (selected[key]["amount"] is None and nutrient["amount"] is not None):
                selected[key] = {
                    "id": key, "name": nutrient["name"], "unit": nutrient["unit"],
                    "amount": nutrient["amount"], "source": row["source"],
                    "sourceVersion": row["version"], "sourceUrl": self._source_url(row),
                    "estimated": False,
                }
        result = {"id": row["id"], "name": row["name"], "source": row["source"],
                  "sourceVersion": row["version"], "sourceUrl": self._source_url(row),
                  "license": row["license"], "basisQuantity": row["basis_quantity"],
                  "basisUnit": row["basis_unit"], "nutrients": list(selected.values())}
        if row["brand"]:
            result["brand"] = row["brand"]
        if row["barcode"]:
            result["barcode"] = row["barcode"]
        return result

    @staticmethod
    def _source_url(row):
        if row["source"] == "usda":
            return "https://fdc.nal.usda.gov/food-details/" + row["native_id"] + "/nutrients"
        if row["source"] == "off":
            return "https://world.openfoodfacts.org/product/" + row["native_id"]
        return row["source_url"]

    def food(self, food_id: str):
        with self.connect() as db:
            row = db.execute("""SELECT f.*,s.source,s.version,s.source_url,s.license
                FROM foods f JOIN source_editions s ON s.edition=f.edition
                WHERE f.id=? AND s.status='ready' AND f.name<>'' AND f.data_type NOT IN ('sample_food','market_acquisition','sub_sample_food','agricultural_acquisition')""", (food_id,)).fetchone()
            return self._food(db, row) if row else None

    def search(self, query: str, limit: int = 20):
        limit = min(max(limit, 1), 50)
        if not query.strip():
            return {"foods": [], "hasMore": False}
        tokens = re.findall(r"[^\W_]+", query, re.UNICODE)[:12]
        if not tokens:
            return {"foods": [], "hasMore": False}
        phrase = " AND ".join('"' + token.replace('"', '""') + '"*' for token in tokens)
        # Exact barcodes and IDs also work; SQL and FTS grammar never receive raw user text.
        with self.connect() as db:
            cursor = db.execute("""SELECT f.id,f.edition,f.native_id,f.name,f.brand,f.barcode,
                    f.basis_quantity,f.basis_unit,f.data_type,
                    s.source,s.version,s.source_url,s.license,s.priority,x.rank AS search_rank
                FROM foods_fts x JOIN foods f ON f.rowid=x.rowid JOIN source_editions s ON s.edition=f.edition
                WHERE foods_fts MATCH ? AND x.rank MATCH 'bm25()' AND s.status='ready' AND f.name<>'' AND f.data_type NOT IN ('sample_food','market_acquisition','sub_sample_food','agricultural_acquisition')
                AND NOT EXISTS (SELECT 1 FROM foods n JOIN source_editions ns ON ns.edition=n.edition
                    WHERE n.native_id=f.native_id AND ns.source=s.source AND ns.status='ready'
                    AND n.name<>'' AND n.data_type NOT IN ('sample_food','market_acquisition','sub_sample_food','agricultural_acquisition')
                    AND (ns.priority>s.priority OR (ns.priority=s.priority AND ns.edition>s.edition)))
                ORDER BY x.rank""", (phrase,))
            # A sole ORDER BY rank lets FTS5 deliver an ordered cursor instead
            # of hydrating/sorting every match (120k for "apple" in full FDC).
            # Explicit bm25() preserves the former ranking even if the FTS
            # default rank mapping changes. See sqlite.org/fts5.html, section 5.2.
            # Read ALL ties at the page boundary before applying the exact
            # former type/edition/id tie-breakers. Never use an arbitrary
            # candidate cap, which could hide the winning edition or food.
            rows, boundary, has_more = [], None, False
            try:
                for row in cursor:
                    if boundary is not None and row["search_rank"] > boundary:
                        has_more = True
                        break
                    rows.append(row)
                    if len(rows) == limit:
                        boundary = row["search_rank"]
            finally:
                cursor.close()
            rows.sort(key=lambda row: (
                row["search_rank"], {"foundation_food": 0, "sr_legacy_food": 1}.get(row["data_type"], 2),
                -row["priority"], row["id"]))
            return {"foods": [self._food(db, row) for row in rows[:limit]],
                    "hasMore": has_more or len(rows) > limit}
