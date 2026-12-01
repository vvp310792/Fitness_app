"""OFF duplicate-identity regressions; no personal diary or model benchmark.

REAL_DUPLICATE_ROWS contains unchanged selected source fields/nutriments from
zero-based Parquet records 68825 and 3385111 (groups 68 and 3385), read directly
on BioInfo on 2026-12-01. Same code, genuinely different composition: 413 vs
459 kcal/100 g. These are projections, NOT copies of all 145 Parquet columns.

Original immutable source (fixture hashes/row ordinals differ after extraction):
https://huggingface.co/datasets/openfoodfacts/product-database/resolve/626c9d8d00af9b89e08ca4e456e8eb26d5d937b0/food.parquet
SHA256: 4fb68d4250fff6dcc4a58296ee8763ac6a82c6b8d0afc42d7d63d1f0c835191a
Database extract: ODbL-1.0, copyright Open Food Facts contributors.
https://world.openfoodfacts.org/terms-of-use
https://opendatacommons.org/licenses/odbl/1-0/

The nonduplicate control is another genuine public row already documented in
tools/nutrition_fixtures/PROVENANCE.md. Padding, malformed identities/macros and
a third identical occurrence below are explicitly synthetic boundary fixtures.
"""
from __future__ import annotations

import copy
import gzip
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from server.nutrition.catalog import Catalog, file_sha256
from server.nutrition.importers import import_off

try:
    import pyarrow as pa
    import pyarrow.parquet as pq
except ImportError:
    pa = pq = None

SOURCE_URL = "https://huggingface.co/datasets/openfoodfacts/product-database/resolve/626c9d8d00af9b89e08ca4e456e8eb26d5d937b0/food.parquet"
VERSION = "TEST-ONLY-OFF-626c9d8-duplicate-projection"
DUPLICATE_CODE = "0059527070430"
REAL_DUPLICATE_ROWS = json.loads(r'''
[
  {
    "brands": "Taste Of Nature",
    "code": "0059527070430",
    "lang": "en",
    "last_modified_t": 1731406456,
    "no_nutrition_data": false,
    "nutriments": [
      {
        "name": "carbon-footprint-from-known-ingredients",
        "value": null,
        "100g": 53.29999923706055,
        "serving": 16,
        "unit": null,
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "fat",
        "value": 5.199999809265137,
        "100g": 17.299999237060547,
        "serving": 5.199999809265137,
        "unit": "g",
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "energy-kcal",
        "value": 124,
        "100g": 413,
        "serving": 124,
        "unit": "kcal",
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "carbohydrates",
        "value": 14.399999618530273,
        "100g": 48,
        "serving": 14.399999618530273,
        "unit": "g",
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "energy",
        "value": 124,
        "100g": 1730,
        "serving": 519,
        "unit": "kcal",
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "proteins",
        "value": 5,
        "100g": 16.700000762939453,
        "serving": 5,
        "unit": "g",
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "fruits-vegetables-legumes-estimate-from-ingredients",
        "value": null,
        "100g": 31,
        "serving": 31,
        "unit": null,
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "fruits-vegetables-nuts-estimate-from-ingredients",
        "value": null,
        "100g": 63,
        "serving": 63,
        "unit": null,
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "nova-group",
        "value": null,
        "100g": 4,
        "serving": 4,
        "unit": null,
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      }
    ],
    "nutrition_data_per": "serving",
    "product_name": [
      {
        "lang": "main",
        "text": "Goji Snack Bars"
      },
      {
        "lang": "fr",
        "text": "Nature Made of Goji Organic Fruit & Nut Bar"
      },
      {
        "lang": "en",
        "text": "Goji Snack Bars"
      }
    ],
    "product_quantity_unit": "g",
    "quantity": "40 g",
    "serving_quantity": "30.0"
  },
  {
    "brands": "Taste of Nature",
    "code": "0059527070430",
    "lang": "fr",
    "last_modified_t": 1732542819,
    "no_nutrition_data": false,
    "nutriments": [
      {
        "name": "fiber",
        "value": 7.599999904632568,
        "100g": 7.599999904632568,
        "serving": 3.0399999618530273,
        "unit": "g",
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "salt",
        "value": 0.10000000149011612,
        "100g": 0.10000000149011612,
        "serving": 0.03999999910593033,
        "unit": "g",
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "proteins",
        "value": 13,
        "100g": 13,
        "serving": 5.199999809265137,
        "unit": "g",
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "sugars",
        "value": 27,
        "100g": 27,
        "serving": 10.800000190734863,
        "unit": "g",
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "nova-group",
        "value": null,
        "100g": 4,
        "serving": 4,
        "unit": null,
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "energy-kcal",
        "value": 459,
        "100g": 459,
        "serving": 184,
        "unit": "kcal",
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "saturated-fat",
        "value": 3.5999999046325684,
        "100g": 3.5999999046325684,
        "serving": 1.440000057220459,
        "unit": "g",
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "energy-kj",
        "value": 1922,
        "100g": 1922,
        "serving": 769,
        "unit": "kJ",
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "fat",
        "value": 28,
        "100g": 28,
        "serving": 11.199999809265137,
        "unit": "g",
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "carbohydrates",
        "value": 38,
        "100g": 38,
        "serving": 15.199999809265137,
        "unit": "g",
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "nutrition-score-fr",
        "value": null,
        "100g": 6,
        "serving": null,
        "unit": null,
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "fruits-vegetables-legumes-estimate-from-ingredients",
        "value": null,
        "100g": 29,
        "serving": 29,
        "unit": null,
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "energy",
        "value": 1922,
        "100g": 1922,
        "serving": 769,
        "unit": "kJ",
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "fruits-vegetables-nuts-estimate-from-ingredients",
        "value": null,
        "100g": 61,
        "serving": 61,
        "unit": null,
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      },
      {
        "name": "sodium",
        "value": 0.03999999910593033,
        "100g": 0.03999999910593033,
        "serving": 0.01600000075995922,
        "unit": "g",
        "prepared_value": null,
        "prepared_100g": null,
        "prepared_serving": null,
        "prepared_unit": null
      }
    ],
    "nutrition_data_per": "100g",
    "product_name": [
      {
        "lang": "main",
        "text": "Goji"
      },
      {
        "lang": "fr",
        "text": "Goji"
      }
    ],
    "product_quantity_unit": "g",
    "quantity": "40g",
    "serving_quantity": "40.0"
  }
]
''')


class OffDuplicateTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.catalog = Catalog(self.root / "catalog.sqlite3")
        source = Path(__file__).with_name("nutrition_fixtures") / "off_public_rows.jsonl"
        self.control = next(json.loads(line) for line in source.read_text().splitlines()
                            if json.loads(line)["code"] == "0000105000219")

    def write_source(self, records, suffix=".jsonl"):
        path = self.root / ("off-fixture" + suffix)
        if suffix == ".parquet":
            pq.write_table(pa.Table.from_pylist(records), path, row_group_size=127)
        else:
            opener = gzip.open if suffix == ".jsonl.gz" else open
            with opener(path, "wt", encoding="utf-8") as stream:
                for product in records:
                    stream.write(json.dumps(product, ensure_ascii=False) + "\n")
        return path

    def load(self, records, suffix=".jsonl"):
        path = self.write_source(records, suffix)
        result = import_off(self.catalog, path, VERSION, SOURCE_URL, file_sha256(path))
        return result, path

    def assert_quarantined(self, records, ordinals, result, path, native=DUPLICATE_CODE):
        with self.catalog.connect() as db:
            quarantined = db.execute(
                "SELECT * FROM source_quarantine ORDER BY row_number").fetchall()
            self.assertEqual(ordinals, [row["row_number"] for row in quarantined])
            for row, ordinal in zip(quarantined, ordinals):
                self.assertEqual(result["edition"], row["edition"])
                self.assertEqual(native, row["native_id"])
                self.assertEqual("duplicateSourceIdentity", row["reason"])
                self.assertEqual(records[ordinal], json.loads(row["raw_json"]))
            self.assertEqual(0, db.execute(
                "SELECT COUNT(*) FROM foods WHERE native_id=?", (native,)).fetchone()[0])
            self.assertEqual(0, db.execute(
                "SELECT COUNT(*) FROM foods_fts WHERE foods_fts MATCH ?", (native,)).fetchone()[0])
            source = db.execute("SELECT * FROM source_editions WHERE edition=?",
                                (result["edition"],)).fetchone()
            self.assertEqual("ready", source["status"])
            self.assertEqual(SOURCE_URL, source["source_url"])
            self.assertEqual(VERSION, source["version"])
            self.assertEqual(file_sha256(path), source["sha256"])
            self.assertEqual("ODbL-1.0", source["license"])
        self.assertEqual([], self.catalog.search(native)["foods"])
        self.assertIsNone(self.catalog.food("off:" + file_sha256(path)[:16] + ":" + native))
        self.assertEqual(1, result["issues"]["duplicateSourceIdentitiesQuarantined"])
        self.assertEqual(len(ordinals), result["issues"]["duplicateSourceRowsQuarantined"])
        self.assertEqual("quarantineAllOccurrences", result["issues"]["duplicateSourceIdentityPolicy"])
        self.assertEqual(0, result["issues"]["duplicateSourceIdentityRowNumberBase"])

    def separated_pair(self):
        # Synthetic unique controls put the genuine second row after an importer
        # batch boundary and several Parquet groups, without changing either row.
        padding = []
        for index in range(501):
            row = copy.deepcopy(self.control)
            row["code"] = f"TEST_ONLY_PADDING_{index:04d}"
            row["product_name"] = [{"lang": "en", "text": f"Synthetic boundary fixture {index}"}]
            padding.append(row)
        return [REAL_DUPLICATE_ROWS[0], self.control, *padding, REAL_DUPLICATE_ROWS[1]]

    def test_real_conflicting_pair_preserves_both_records_and_provenance(self):
        records = [REAL_DUPLICATE_ROWS[0], self.control, REAL_DUPLICATE_ROWS[1]]
        result, path = self.load(records)
        self.assertEqual(1, result["foodCount"])
        self.assert_quarantined(records, [0, 2], result, path)
        self.assertEqual("fullJsonlRecord", result["issues"]["duplicateSourceIdentityRawCoverage"])
        energies = [next(n["100g"] for n in row["nutriments"] if n["name"] == "energy-kcal")
                    for row in REAL_DUPLICATE_ROWS]
        self.assertEqual([413.0, 459.0], energies)
        self.assertEqual([], self.catalog.search("Goji")["foods"])

    def test_late_real_duplicate_in_gzip_never_enters_consumer_index(self):
        records = self.separated_pair()
        result, path = self.load(records, ".jsonl.gz")
        self.assertEqual(502, result["foodCount"])
        self.assert_quarantined(records, [0, len(records) - 1], result, path)

    @unittest.skipIf(pa is None, "optional pyarrow is needed for the real Parquet path")
    def test_parquet_pair_across_groups_preserves_importer_projection(self):
        records = copy.deepcopy(self.separated_pair())
        for row in records:
            row["test_only_unselected_column"] = "Synthetic source-only projection check"
        result, path = self.load(records, ".parquet")
        # Source-only columns stay in the original file. The quarantine explicitly
        # promises the importer projection, not all columns in the Parquet row.
        projected = [{key: value for key, value in row.items()
                      if key != "test_only_unselected_column"} for row in records]
        self.assertEqual(502, result["foodCount"])
        self.assert_quarantined(projected, [0, len(records) - 1], result, path)
        self.assertEqual("projectedParquetImporterRecord; full row remains in source archive",
                         result["issues"]["duplicateSourceIdentityRawCoverage"])
        self.assertIn("test_only_unselected_column", pq.ParquetFile(path).schema_arrow.names)

    def test_reversing_occurrences_cannot_choose_a_different_winner(self):
        records = [REAL_DUPLICATE_ROWS[1], self.control, REAL_DUPLICATE_ROWS[0]]
        result, path = self.load(records)
        self.assertEqual(1, result["foodCount"])
        self.assert_quarantined(records, [0, 2], result, path)
        self.assertEqual([], self.catalog.search("Goji")["foods"])

    def test_identical_third_occurrence_is_retained_as_a_separate_source_row(self):
        records = [REAL_DUPLICATE_ROWS[0], self.control, REAL_DUPLICATE_ROWS[1],
                   copy.deepcopy(REAL_DUPLICATE_ROWS[0])]
        result, path = self.load(records)
        self.assertEqual(1, result["foodCount"])
        self.assert_quarantined(records, [0, 2, 3], result, path)

    def test_identity_collision_is_detected_before_name_and_macro_filters(self):
        for defect in ("missing_name", "implausible_macro"):
            with self.subTest(defect=defect):
                self.catalog = Catalog(self.root / (defect + ".sqlite3"))
                damaged = copy.deepcopy(REAL_DUPLICATE_ROWS[1])
                if defect == "missing_name":
                    damaged["product_name"] = []
                else:
                    damaged["nutriments"] = [{"name": "fat", "100g": 510.0}]
                records = [REAL_DUPLICATE_ROWS[0], self.control, damaged]
                result, path = self.load(records)
                self.assert_quarantined(records, [0, 2], result, path)
                self.assertEqual(0, result["issues"].get("missingProductIdentityOrName", 0))
                self.assertEqual(0, result["issues"].get("implausiblePer100gValuesQuarantined", 0))

    def test_jsonl_preflight_matches_normalized_native_identity(self):
        first = copy.deepcopy(REAL_DUPLICATE_ROWS[0])
        second = copy.deepcopy(REAL_DUPLICATE_ROWS[1])
        first["code"], second["code"] = 42, "42"  # Synthetic JSON type collision.
        invalid = copy.deepcopy(self.control)
        invalid["code"] = float("nan")  # Main import normalizes this to unknown.
        valid = copy.deepcopy(self.control)
        valid["code"] = "nan"  # A literal string must not collide with numeric NaN.
        records = [first, self.control, second, invalid, valid]
        result, path = self.load(records)
        self.assertEqual(2, result["foodCount"])
        self.assert_quarantined(records, [0, 2], result, path, native="42")
        self.assertEqual(1, result["issues"]["nonFiniteValuesNormalizedToUnknown"])
        self.assertEqual(1, result["issues"]["missingProductIdentityOrName"])

    def test_reimport_is_a_noop_without_rescanning_or_recreating_quarantine(self):
        records = [REAL_DUPLICATE_ROWS[0], self.control, REAL_DUPLICATE_ROWS[1]]
        result, path = self.load(records)
        with mock.patch("server.nutrition.importers._off_duplicate_codes",
                        side_effect=AssertionError("An already ready edition must not be rescanned")):
            repeated = import_off(self.catalog, path, VERSION, SOURCE_URL, file_sha256(path))
        self.assertTrue(repeated["alreadyImported"])
        self.assertEqual(result["edition"], repeated["edition"])
        self.assertEqual(1, len(self.catalog.status()["sources"]))
        self.assert_quarantined(records, [0, 2], result, path)


if __name__ == "__main__":
    unittest.main(verbosity=2)

