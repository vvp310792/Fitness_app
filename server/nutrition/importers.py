"""Streaming public-source importers. Raw archives remain outside the repository."""
from __future__ import annotations

import csv
import gzip
import io
import json
import math
import re
import sqlite3
import zipfile
from collections import Counter
from pathlib import Path

from .catalog import (Catalog, OFF_CANONICAL, USDA_CANONICAL, USDA_PREFERENCE,
                      canonical_json, canonical_unit, file_sha256, finite_amount)

csv.field_size_limit(16 * 1024 * 1024)


def _edition(db, source, version, url, license_name, digest, priority):
    existing = db.execute("SELECT * FROM source_editions WHERE source=? AND version=?", (source, version)).fetchone()
    if existing:
        if existing["sha256"] != digest:
            raise ValueError("source version already exists with a different SHA-256")
        if existing["status"] != "ready":
            raise ValueError("incomplete source edition exists; inspect it before recovery")
        return existing["edition"], True
    duplicate_content = db.execute("SELECT version FROM source_editions WHERE source=? AND sha256=?", (source, digest)).fetchone()
    if duplicate_content:
        raise ValueError("this source content is already imported under version " + duplicate_content["version"])
    cur = db.execute("""INSERT INTO source_editions(source,version,source_url,license,sha256,priority,status)
        VALUES(?,?,?,?,?,?,'building')""", (source, version, url, license_name, digest, priority))
    return cur.lastrowid, False


def _source_id(source, content_hash, native_id):
    # Stable across rebuilds/import ordering; never point an old foodId at another edition.
    return f"{source}:{content_hash[:16]}:{native_id}"


def _index_and_finish(db, edition, issues):
    db.execute("""INSERT INTO foods_fts(rowid,name,brand,search_text)
        SELECT rowid,name,brand,search_text FROM foods WHERE edition=? AND name<>'' AND data_type NOT IN ('sample_food','market_acquisition','sub_sample_food','agricultural_acquisition')""", (edition,))
    raw_count = db.execute("SELECT COUNT(*) FROM foods WHERE edition=?", (edition,)).fetchone()[0]
    count = db.execute("SELECT COUNT(*) FROM foods WHERE edition=? AND name<>'' AND data_type NOT IN ('sample_food','market_acquisition','sub_sample_food','agricultural_acquisition')", (edition,)).fetchone()[0]
    internal_count = db.execute("SELECT COUNT(*) FROM foods WHERE edition=? AND data_type IN ('sample_food','market_acquisition','sub_sample_food','agricultural_acquisition')", (edition,)).fetchone()[0]
    if internal_count:
        issues["internalAcquisitionRowsHidden"] = internal_count
    obs = db.execute("SELECT COUNT(*) FROM observations o JOIN foods f ON f.id=o.food_id WHERE f.edition=?", (edition,)).fetchone()[0]
    if count == 0 or obs == 0:
        raise ValueError("source has no usable food or nutrient records")
    db.execute("""UPDATE source_editions SET status='ready',food_count=?,observation_count=?,issues_json=? WHERE edition=?""",
               (count, obs, canonical_json(dict(issues)), edition))
    return {"edition": edition, "foodCount": count, "observationCount": obs, "issues": dict(issues)}


def import_usda(catalog: Catalog, path: str | Path, version: str, source_url: str,
                expected_sha256: str | None = None, priority: int = 0):
    """Import original FDC CSV ZIP, with a single transaction per source edition.

    Failed/partial imports are never published and roll back. Different editions
    are retained; higher priority (e.g. corrected Foundation v2) wins search only.
    The diary always retains its original nutrient snapshots.
    """
    path = Path(path)
    digest = file_sha256(path)
    if expected_sha256 is not None and digest != expected_sha256.lower():
        raise ValueError("source SHA-256 mismatch")
    issues = Counter()
    with zipfile.ZipFile(path) as archive:
        corrupt = archive.testzip()
        if corrupt:
            raise ValueError("ZIP CRC failed: " + corrupt)
        names = {}
        for member in archive.namelist():
            base = Path(member).name
            if base.endswith(".csv"):
                if base in names:
                    raise ValueError("duplicate CSV member: " + base)
                names[base] = member
        for required in ("food.csv", "nutrient.csv", "food_nutrient.csv"):
            if required not in names:
                raise ValueError("missing required CSV: " + required)

        def rows(name):
            if name not in names:
                return
            with archive.open(names[name]) as stream, io.TextIOWrapper(stream, encoding="utf-8-sig", newline="") as text:
                yield from csv.DictReader(text)

        with catalog.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            edition, exists = _edition(db, "usda", version, source_url, "CC0-1.0", digest, priority)
            if exists:
                return {"edition": edition, "alreadyImported": True, "sha256": digest}
            for nutrient in rows("nutrient.csv"):
                native = int(nutrient["id"])
                db.execute("INSERT INTO nutrient_definitions VALUES(?,?,?,?,?,?,?)", (
                    edition, str(native), USDA_CANONICAL.get(native, f"usda_{native}"),
                    nutrient["name"], canonical_unit(nutrient["unit_name"]),
                    USDA_PREFERENCE.get(native, 0), canonical_json(nutrient)))
            batch = []
            for row_number, food in enumerate(rows("food.csv")):
                native = food["fdc_id"]
                name = food.get("description", "").strip()
                if not native:
                    raise ValueError("missing food identity")
                if not name:
                    if food.get("data_type") in ("sample_food", "market_acquisition", "sub_sample_food", "agricultural_acquisition"):
                        issues["unnamedInternalSampleRows"] += 1
                    else:
                        # Keep native identity, raw data and all linked observations; no invented name.
                        # Positive row numbers are food.csv, negative numbers are orphan portions.
                        issues["missingFoodNameQuarantined"] += 1
                        db.execute("INSERT INTO source_quarantine VALUES(?,?,?,?,?)", (
                            edition, row_number + 1, native, "food.csv:missingName", canonical_json(food)))
                batch.append((_source_id("usda", digest, native), edition, native, name,
                              food.get("data_type", ""), "", "", 100, "g", native, canonical_json(food)))
                if len(batch) >= 2000:
                    db.executemany("INSERT INTO foods VALUES(?,?,?,?,?,?,?,?,?,?,?)", batch)
                    batch.clear()
            if batch:
                db.executemany("INSERT INTO foods VALUES(?,?,?,?,?,?,?,?,?,?,?)", batch)
            batch = []
            for value in rows("food_nutrient.csv"):
                amount = finite_amount(value.get("amount"))
                if amount is None:
                    issues["unknownOrInvalidNutrientAmount"] += 1
                batch.append((_source_id("usda", digest, value["fdc_id"]), value["nutrient_id"],
                              value["id"], amount, canonical_json(value)))
                if len(batch) >= 5000:
                    db.executemany("INSERT INTO observations VALUES(?,?,?,?,?)", batch)
                    batch.clear()
            if batch:
                db.executemany("INSERT INTO observations VALUES(?,?,?,?,?)", batch)
            for row in rows("branded_food.csv"):
                brand = row.get("brand_name") or row.get("brand_owner") or ""
                barcode = row.get("gtin_upc") or ""
                db.execute("UPDATE foods SET brand=?,barcode=?,search_text=search_text||' '||? WHERE id=?", (
                    brand, barcode, " ".join((brand, barcode, row.get("ingredients", ""))),
                    _source_id("usda", digest, row["fdc_id"])))
            measures = {r["id"]: r.get("name", "") for r in rows("measure_unit.csv")}
            batch = []
            for row_number, row in enumerate(rows("food_portion.csv")):
                if not db.execute("SELECT 1 FROM foods WHERE id=?", (_source_id("usda", digest, row["fdc_id"]),)).fetchone():
                    issues["orphanPortionRowsQuarantined"] += 1
                    db.execute("INSERT INTO source_quarantine VALUES(?,?,?,?,?)", (
                        edition, -(row_number + 1), row["fdc_id"], "food_portion.csv:missingFoodReference", canonical_json(row)))
                    continue
                batch.append((_source_id("usda", digest, row["fdc_id"]), row["id"], finite_amount(row.get("amount")),
                              measures.get(row.get("measure_unit_id", ""), ""),
                              " ".join(filter(None, (row.get("portion_description", ""), row.get("modifier", "")))),
                              finite_amount(row.get("gram_weight")), canonical_json(row)))
                if len(batch) >= 5000:
                    db.executemany("INSERT INTO portions VALUES(?,?,?,?,?,?,?)", batch)
                    batch.clear()
            if batch:
                db.executemany("INSERT INTO portions VALUES(?,?,?,?,?,?,?)", batch)
            result = _index_and_finish(db, edition, issues)
    return {**result, "sha256": digest, "source": "usda", "version": version}


def _off_values(product):
    """Adapt both native JSONL and the official Hugging Face nested Parquet export."""
    raw = product.get("nutriments") or {}
    if isinstance(raw, dict):
        return raw
    converted = {}
    if isinstance(raw, list):
        for row in raw:
            if not isinstance(row, dict) or not row.get("name"):
                continue
            name = row["name"]
            for key, value in row.items():
                if key != "name" and value is not None:
                    converted[name + "_" + key] = value
    return converted


def _off_names(product):
    values = product.get("product_name")
    pairs = []
    if isinstance(values, list):
        for row in values:
            if isinstance(row, dict) and row.get("text"):
                pairs.append((row.get("lang", ""), str(row["text"])))
    elif isinstance(values, str) and values.strip():
        pairs.append((product.get("lang", ""), values.strip()))
    for key, value in product.items():
        if key.startswith("product_name_") and isinstance(value, str) and value.strip():
            pairs.append((key[len("product_name_"):], value.strip()))
    lang = product.get("lang") or product.get("lc") or ""
    preferred = next((name for lc, name in pairs if lc == "ru"), None)
    preferred = preferred or next((name for lc, name in pairs if lc == lang), None)
    return preferred or (pairs[0][1] if pairs else ""), " ".join(dict.fromkeys(name for _, name in pairs))


def off_records(path: Path):
    if path.suffix == ".parquet":
        try:
            import pyarrow.parquet as pq
        except ImportError as exc:
            raise RuntimeError("Parquet import requires pyarrow; JSONL does not") from exc
        parquet = pq.ParquetFile(path)
        wanted = {"code", "product_name", "lang", "lc", "brands", "nutriments", "nutrition_data_per",
                  "product_quantity_unit", "quantity", "serving_quantity", "serving_quantity_unit",
                  "last_modified_t", "no_nutrition_data", "nutrition_data", "nutrition_data_prepared"}
        columns = [n for n in parquet.schema_arrow.names if n in wanted or n.startswith("product_name_")]
        for batch in parquet.iter_batches(batch_size=500, columns=columns):
            yield from batch.to_pylist()
        return
    opener = gzip.open if path.suffix == ".gz" else open
    with opener(path, "rt", encoding="utf-8") as stream:
        for line in stream:
            if line.strip():
                yield json.loads(line)


def _off_basis(product):
    unit = product.get("product_quantity_unit") or product.get("serving_quantity_unit")
    if unit in ("g", "kg", "mg"):
        return "g"
    if unit in ("ml", "cl", "dl", "l", "L"):
        return "ml"
    quantity = str(product.get("quantity") or "").lower().replace(" ", "")
    if re.search(r"\d(?:ml|cl|dl|l|мл|л)\b", quantity):
        return "ml"
    if re.search(r"\d(?:g|kg|mg|г|кг)\b", quantity):
        return "g"
    return None


def _off_nutrient(name, value):
    if name in OFF_CANONICAL:
        canonical_id, unit, factor = OFF_CANONICAL[name]
        return canonical_id, unit, None if value is None else value * factor
    if name in ("energy", "energy-kj"):
        return "off_energy_kj", "kJ", value
    if name == "alcohol":
        return "off_alcohol_volume_percent", "% vol", value
    if name == "ph":
        return "off_ph", "pH", value
    return "off_" + name.replace("-", "_"), "g", value



def _strict_numbers(value, issues):
    """Parquet/JSONL may contain NaN; raw source is retained and conversion is audited."""
    if isinstance(value, float) and not math.isfinite(value):
        issues["nonFiniteValuesNormalizedToUnknown"] += 1
        return None
    if isinstance(value, dict):
        return {str(k): _strict_numbers(v, issues) for k, v in value.items()}
    if isinstance(value, list):
        return [_strict_numbers(v, issues) for v in value]
    return value


def _off_duplicate_codes(path: Path):
    """Find every ambiguous identity before publishing any of its occurrences.

    The verified OFF 626c9d8d00af Parquet has 61 repeated codes / 122 rows,
    sometimes millions of records apart and with different nutrient values.
    A code-column preflight avoids keeping millions of full products in memory.
    JSONL normalizes only the identity in the same way as the main import pass.
    """
    if path.suffix == ".parquet":
        try:
            import pyarrow.compute as pc
            import pyarrow.parquet as pq
        except ImportError as exc:
            raise RuntimeError("Parquet import requires pyarrow; JSONL does not") from exc
        with pq.ParquetFile(path) as parquet:
            counts = pc.value_counts(parquet.read(columns=["code"]).column("code"))
        repeated = counts.filter(pc.greater(counts.field("counts"), 1))
        return {str(code): row["counts"] for row in repeated.to_pylist()
                if (code := _strict_numbers(row["values"], Counter()))}
    counts = Counter()
    for product in off_records(path):
        if not isinstance(product, dict):
            raise ValueError("OFF row is not an object")
        native = str(_strict_numbers(product.get("code"), Counter()) or "")
        if native:
            counts[native] += 1
    return {native: count for native, count in counts.items() if count > 1}


def import_off(catalog: Catalog, path: str | Path, version: str, source_url: str,
               expected_sha256: str | None = None, priority: int = 0):
    path = Path(path)
    digest = file_sha256(path)
    if expected_sha256 is not None and digest != expected_sha256.lower():
        raise ValueError("source SHA-256 mismatch")
    issues = Counter()
    definitions = set()
    with catalog.connect() as db:
        db.execute("BEGIN IMMEDIATE")
        edition, exists = _edition(db, "off", version, source_url, "ODbL-1.0", digest, priority)
        if exists:
            return {"edition": edition, "alreadyImported": True, "sha256": digest}
        duplicate_codes = _off_duplicate_codes(path)
        if duplicate_codes:
            issues["duplicateSourceIdentitiesQuarantined"] = len(duplicate_codes)
            issues["duplicateSourceIdentityPolicy"] = "quarantineAllOccurrences"
            issues["duplicateSourceIdentityRawCoverage"] = (
                "projectedParquetImporterRecord; full row remains in source archive"
                if path.suffix == ".parquet" else "fullJsonlRecord")
            issues["duplicateSourceIdentityRowNumberBase"] = 0
        for row_number, product in enumerate(off_records(path)):
            product = _strict_numbers(product, issues)
            if not isinstance(product, dict):
                raise ValueError("OFF row is not an object")
            native = str(product.get("code") or "")
            if native in duplicate_codes:
                # Preserve EVERY occurrence, including the first, before name or
                # macro filtering. No first/last/latest winner enters foods/FTS.
                # Parquet raw_json is the complete importer projection, NOT all
                # 145 source columns. The zero-based ordinal plus edition SHA,
                # URL and version locates the full row in the unchanged archive.
                issues["duplicateSourceRowsQuarantined"] += 1
                db.execute("INSERT INTO source_quarantine VALUES(?,?,?,?,?)", (
                    edition, row_number, native, "duplicateSourceIdentity", canonical_json(product)))
                continue
            name, search_names = _off_names(product)
            if not native or not name or len(native) > 64:
                issues["missingProductIdentityOrName"] += 1
                continue
            values = _off_values(product)
            basis_unit = _off_basis(product)
            bad_macro = False
            if basis_unit == "g":
                for field in ("fat_100g", "proteins_100g", "carbohydrates_100g", "carbohydrates-total_100g"):
                    amount = finite_amount(values.get(field))
                    if amount is not None and amount > 105:
                        bad_macro = True
                kcal = finite_amount(values.get("energy-kcal_100g"))
                if kcal is not None and kcal > 1100:
                    bad_macro = True
            if bad_macro:
                issues["implausiblePer100gValuesQuarantined"] += 1
                db.execute("INSERT INTO source_quarantine VALUES(?,?,?,?,?)", (
                    edition, row_number, native, "implausiblePer100gValues", canonical_json(product)))
                continue
            if basis_unit is None:
                # Preserve the source record, but do not pretend ambiguous 100 g /
                # 100 ml means grams. Unknown basis -> quantities unavailable.
                issues["unknownMassOrVolumeBasis"] += 1
            food_id = _source_id("off", digest, native)
            raw = {k: product.get(k) for k in ("code", "product_name", "lang", "lc", "brands", "nutriments",
                                              "nutrition_data_per", "product_quantity_unit", "quantity",
                                              "serving_quantity", "serving_quantity_unit", "last_modified_t")}
            brand = product.get("brands") or ""
            if isinstance(brand, list):
                brand = ", ".join(map(str, brand))
            db.execute("INSERT INTO foods VALUES(?,?,?,?,?,?,?,?,?,?,?)", (
                food_id, edition, native, name, "branded_food", str(brand), native, 100, basis_unit or "g",
                " ".join((search_names, str(brand), native)), canonical_json(raw)))
            for key, raw_amount in values.items():
                if not key.endswith("_100g") or "_prepared_" in key:
                    continue
                nutrient_name = key[:-5]
                # Computed quality / environmental scores are not nutrient mass.
                if nutrient_name.startswith(("nutrition-score", "nutriscore", "carbon-footprint", "fruits-vegetables", "nova-group")):
                    continue
                amount = finite_amount(raw_amount)
                if basis_unit is None:
                    amount = None
                canonical_id, unit, amount = _off_nutrient(nutrient_name, amount)
                if nutrient_name not in definitions:
                    db.execute("INSERT INTO nutrient_definitions VALUES(?,?,?,?,?,?,?)", (
                        edition, nutrient_name, canonical_id, nutrient_name, unit, 0,
                        canonical_json({"originalUnit": "normalized grams except energy/volume/pH", "field": key})))
                    definitions.add(nutrient_name)
                obs = {k: v for k, v in values.items() if k == nutrient_name or k.startswith(nutrient_name + "_")}
                db.execute("INSERT INTO observations VALUES(?,?,?,?,?)", (food_id, nutrient_name, key, amount, canonical_json(obs)))
        result = _index_and_finish(db, edition, issues)
    return {**result, "sha256": digest, "source": "off", "version": version}


ION_KNOWN = {
    "kcal": ("energy_kcal", "Энергетическая ценность", "kcal"),
    "prot": ("protein_g", "Белки", "g"),
    "fat": ("fat_g", "Жиры", "g"),
    # The Russian source does not establish total-vs-available carbohydrate semantics.
    "carbh": ("ion_carbohydrate", "Углеводы (определение ФИЦ)", "g"),
}
ION_COMPOSITION = ("kcal", "prot", "fat", "satur", "cholest", "carbh", "starch", "mdsug", "sugar_ad",
                   "diet_fibre", "ethanol", "a_vit", "carot", "ret_equiv", "b1", "b2", "pp", "c",
                   "salt_ad", "na", "k", "ca", "p", "fe", "mg", "water")


def import_ion(catalog: Catalog, path: str | Path, version: str, source_url: str,
               expected_sha256: str | None = None, priority: int = 0):
    """Restricted private reference import of the public FIC page, not a book scan.

    The 2026-12-01 public JavaScript table has a large shifted-column block. Every
    structurally damaged/duplicate/suspect row is quarantined, never repaired by
    guesswork. Only four units independently established by the page are exposed.
    Other original values survive in raw JSON with unknown amount/unit in the API.
    """
    path = Path(path)
    digest = file_sha256(path)
    if expected_sha256 and digest != expected_sha256.lower():
        raise ValueError("source SHA-256 mismatch")
    def invalid_constant(value):
        raise ValueError("ION input must be strict JSON; record NaN normalization in the extraction audit")
    products = json.loads(path.read_text(encoding="utf-8"), parse_constant=invalid_constant)
    if not isinstance(products, list) or not products:
        raise ValueError("expected a nonempty original ION row array")
    codes = Counter(str(row.get("code")) for row in products if isinstance(row, dict))
    issues = Counter()
    issues["nutrientUnitsUnverified"] = len(ION_COMPOSITION) - len(ION_KNOWN)
    issues["redistributionLicenseUnspecified"] = 1
    with catalog.connect() as db:
        db.execute("BEGIN IMMEDIATE")
        edition, exists = _edition(db, "ion", version, source_url,
                                   "Terms unspecified; private reference only; no redistribution grant", digest, priority)
        if exists:
            return {"edition": edition, "alreadyImported": True, "sha256": digest}
        for field in ION_COMPOSITION:
            canonical_id, name, unit = ION_KNOWN.get(field, ("ion_" + field, field + " (единица не подтверждена)", "unknown"))
            db.execute("INSERT INTO nutrient_definitions VALUES(?,?,?,?,?,?,?)",
                       (edition, field, canonical_id, name, unit, 0, canonical_json({"field": field, "unitVerified": field in ION_KNOWN})))
        for index, row in enumerate(products):
            reason = None
            if not isinstance(row, dict):
                reason, native = "notAnObject", str(index)
            else:
                native = str(row.get("code", ""))
                if not native or not isinstance(row.get("prod"), str) or not row["prod"].strip():
                    reason = "missingIdentityOrName"
                elif codes[native] > 1:
                    reason = "duplicateSourceIdentity"
                elif not isinstance(row.get("Еврокод_2"), (int, float)) or isinstance(row.get("Еврокод_2"), bool):
                    reason = "structuralColumnShift"
                else:
                    measured = {key: finite_amount(row.get(key)) for key in ION_KNOWN}
                    if any(row.get(key) is not None and measured[key] is None for key in ION_KNOWN):
                        reason = "invalidMacroAmount"
                    elif measured["kcal"] is not None and measured["kcal"] > 1000:
                        reason = "implausibleEnergy"
                    elif any(measured[key] is not None and measured[key] > 100 for key in ("prot", "fat", "carbh")):
                        reason = "implausibleMacroMass"
                    elif all(measured[key] is not None for key in ION_KNOWN):
                        approximate = 4 * (measured["prot"] + measured["carbh"]) + 9 * measured["fat"]
                        if measured["prot"] + measured["fat"] + measured["carbh"] > 105 or abs(approximate - measured["kcal"]) > max(150, measured["kcal"] * 0.5):
                            reason = "energyMacroAuditFailed"
            if reason:
                issues[reason] += 1
                db.execute("INSERT INTO source_quarantine VALUES(?,?,?,?,?)", (edition, index, native, reason, canonical_json(row)))
                continue
            food_id = _source_id("ion", digest, native)
            db.execute("INSERT INTO foods VALUES(?,?,?,?,?,?,?,?,?,?,?)", (
                food_id, edition, native, row["prod"].strip(), "reference_food", "", "", 100, "g", native, canonical_json(row)))
            for field in ION_COMPOSITION:
                amount = finite_amount(row.get(field)) if field in ION_KNOWN else None
                db.execute("INSERT INTO observations VALUES(?,?,?,?,?)", (food_id, field, field, amount,
                           canonical_json({"originalValue": row.get(field), "originalField": field,
                                           "unitVerified": field in ION_KNOWN})))
        result = _index_and_finish(db, edition, issues)
    return {**result, "sha256": digest, "source": "ion", "version": version}
