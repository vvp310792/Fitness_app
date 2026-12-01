"""Contract/security/source regressions. Public fixtures are documented separately.

Artificial requests below exercise protocols and numerical boundaries only; they
are not personal diary data or recognition accuracy benchmarks.
"""
from __future__ import annotations

import base64
import csv
import hashlib
import io
import json
import sqlite3
import sys
import tempfile
import types
import unittest
import zipfile
from pathlib import Path
from unittest import mock
from uuid import uuid4

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import httpx
from fastapi.testclient import TestClient
from PIL import Image
from pydantic import ValidationError

from server.nutrition.app import create_app
from server.nutrition.archive import Archiver, YandexDisk, allowed_yandex_url
from server.nutrition.auth import FirebaseAuthenticator
from server.nutrition.catalog import Catalog, file_sha256
from server.nutrition.client import Mirror, export_csv
from server.nutrition.config import Settings
from server.nutrition.diary import Diary, IdentityReuse, InvalidCursor
from server.nutrition.errors import ServiceError
from server.nutrition.images import decode_image
from server.nutrition.importers import import_off, import_usda
from server.nutrition.recognition import Candidate, Extraction, OllamaExtractor, Recognizer, bounded_hints, evidence_matches
from server.nutrition.schema import ArchiveRequest, Meal, NutrientValue, RecognitionRequest, SyncRequest

FIXTURES = Path(__file__).with_name("nutrition_fixtures")
SR = FIXTURES / "usda_sr_public_subset.zip"
FOUNDATION = FIXTURES / "usda_foundation_public_subset.zip"
OFF = FIXTURES / "off_public_rows.jsonl"


def uid():
    return str(uuid4())


def day_mutation(day="2026-12-01", revision=0, complete=True):
    return {"mutationId": uid(), "kind": "day", "id": day, "baseRevision": revision,
            "deleted": False, "payload": {"date": day, "complete": complete}}


def public_catalog(path):
    c = Catalog(path)
    import_usda(c, SR, "SR-public-subset", "https://fdc.nal.usda.gov/", file_sha256(SR))
    return c


def tiny_image():
    buffer = io.BytesIO()
    Image.new("RGB", (2, 2), "white").save(buffer, "PNG")
    raw = buffer.getvalue()
    return raw, base64.b64encode(raw).decode("ascii")


class CatalogTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.catalog = public_catalog(Path(self.tmp.name) / "catalog.db")

    def test_existing_catalog_reopens_while_source_writer_has_uncommitted_changes(self):
        # Reproduce API restart during a long source import, with an actual
        # SQLite writer. Readers must keep seeing the last committed catalogue.
        with self.catalog.connect() as writer:
            writer.execute("BEGIN IMMEDIATE")
            writer.execute("UPDATE source_editions SET status='building'")
            try:
                reopened = Catalog(self.catalog.path)
                self.assertEqual(reopened.status()["sources"][0]["status"], "ready")
                spinach = reopened.search("Spinach raw")["foods"][0]
                self.assertEqual(spinach["sourceVersion"], "SR-public-subset")
            finally:
                writer.rollback()

    def test_real_usda_nutrients_units_and_known_zero(self):
        spinach = self.catalog.search("Spinach raw")["foods"][0]
        values = {n["id"]: n for n in spinach["nutrients"]}
        for key, amount in {"energy_kcal": 23, "protein_g": 2.86, "fiber_g": 2.2,
                            "magnesium_mg": 79, "vitamin_c_mg": 28.1, "folate_dfe_ug": 194,
                            "vitamin_a_rae_ug": 469}.items():
            self.assertEqual(values[key]["amount"], amount)
        self.assertEqual(values["magnesium_mg"]["unit"], "mg")
        self.assertEqual(values["folate_dfe_ug"]["unit"], "ug")
        self.assertTrue(all(v["sourceVersion"] == "SR-public-subset" for v in values.values()))
        butter = self.catalog.search("Butter salted")["foods"][0]
        self.assertEqual(next(n["amount"] for n in butter["nutrients"] if n["id"] == "fiber_g"), 0)
        self.assertGreater(len(values), 70)  # vitamins/minerals/amino acids remain available

    def test_foundation_hides_samples_quarantines_orphans_and_preserves_unknown(self):
        imported = import_usda(self.catalog, FOUNDATION, "Foundation-subset", "https://fdc.nal.usda.gov/", file_sha256(FOUNDATION), 100)
        self.assertEqual(imported["foodCount"], 2)
        self.assertEqual(imported["issues"]["internalAcquisitionRowsHidden"], 1)
        self.assertEqual(imported["issues"]["orphanPortionRowsQuarantined"], 1)
        self.assertEqual(self.catalog.search("1757383")["foods"], [])
        hidden = "usda:" + file_sha256(FOUNDATION)[:16] + ":1757383"
        self.assertIsNone(self.catalog.food(hidden))
        chicken = self.catalog.search("Chicken drumstick")["foods"][0]
        carb = next(n for n in chicken["nutrients"] if n["id"] == "carbohydrate_g")
        self.assertIsNone(carb["amount"])
        with self.catalog.connect() as db:
            raw = db.execute("SELECT raw_json FROM observations WHERE food_id=? AND native_id='1005'", (chicken["id"],)).fetchone()[0]
            self.assertLess(float(json.loads(raw)["amount"]), 0)  # original is never rewritten
            self.assertEqual(db.execute("SELECT COUNT(*) FROM source_quarantine").fetchone()[0], 1)

    def test_source_identity_is_content_stable_and_import_idempotent(self):
        original = self.catalog.search("Spinach")["foods"][0]
        second = Catalog(Path(self.tmp.name) / "other.db")
        import_usda(second, FOUNDATION, "Foundation-first", "https://fdc.nal.usda.gov/", file_sha256(FOUNDATION))
        import_usda(second, SR, "SR-public-subset", "https://fdc.nal.usda.gov/", file_sha256(SR))
        self.assertEqual(original["id"], second.search("Spinach")["foods"][0]["id"])
        again = import_usda(second, SR, "SR-public-subset", "https://fdc.nal.usda.gov/", file_sha256(SR))
        self.assertTrue(again["alreadyImported"])
        with self.assertRaises(ValueError):
            import_usda(second, SR, "not-published", "https://fdc.nal.usda.gov/", "0" * 64)
        self.assertEqual(len(second.status()["sources"]), 2)

    def test_unnamed_source_food_retains_observations_and_cannot_hide_older_usable_food(self):
        # Fault injection matching actual full-FDC unnamed consumer rows, not a food benchmark.
        original = self.catalog.search("Butter salted")["foods"][0]
        damaged = Path(self.tmp.name) / "unnamed-source.zip"
        with zipfile.ZipFile(SR) as source, zipfile.ZipFile(damaged, "w") as target:
            for name in source.namelist():
                content = source.read(name)
                if name.endswith("/food.csv"):
                    reader = csv.DictReader(io.StringIO(content.decode("utf-8")))
                    output = io.StringIO(newline="")
                    writer = csv.DictWriter(output, fieldnames=reader.fieldnames)
                    writer.writeheader()
                    for row in reader:
                        if row["fdc_id"] == "173410":
                            row["description"] = ""
                        writer.writerow(row)
                    content = output.getvalue().encode("utf-8")
                target.writestr(name, content)
        imported = import_usda(self.catalog, damaged, "fault-injection-newer-edition", "https://fdc.nal.usda.gov/", file_sha256(damaged), 100)
        self.assertEqual(imported["foodCount"], 1)
        self.assertEqual(imported["issues"]["missingFoodNameQuarantined"], 1)
        hidden_id = "usda:" + file_sha256(damaged)[:16] + ":173410"
        self.assertIsNone(self.catalog.food(hidden_id))
        self.assertEqual(self.catalog.search("Butter salted")["foods"][0]["id"], original["id"])
        with self.catalog.connect() as db:
            raw = db.execute("SELECT raw_json FROM source_quarantine WHERE reason='food.csv:missingName'").fetchone()[0]
            self.assertEqual(json.loads(raw)["description"], "")
            new_count = db.execute("SELECT COUNT(*) FROM observations WHERE food_id=?", (hidden_id,)).fetchone()[0]
            old_count = db.execute("SELECT COUNT(*) FROM observations WHERE food_id=?", (original["id"],)).fetchone()[0]
            self.assertEqual(new_count, old_count)
            self.assertGreater(new_count, 0)

    def test_fts_input_cannot_inject_sql_or_fts_operators(self):
        self.assertEqual(self.catalog.search('" OR *; DROP TABLE foods; --')["foods"], [])
        self.assertEqual(len(self.catalog.search("Spinach")["foods"]), 1)
        self.assertEqual(len(self.catalog.search("raw", -99)["foods"]), 1)

    def test_real_off_nested_rows_gram_normalization_and_quality_quarantine(self):
        result = import_off(self.catalog, OFF, "OFF-public-fixture-20261201", "https://huggingface.co/datasets/openfoodfacts/product-database", file_sha256(OFF))
        self.assertEqual(result["foodCount"], 3)
        self.assertEqual(result["issues"]["implausiblePer100gValuesQuarantined"], 1)
        green = self.catalog.search("0000105000219")["foods"][0]
        nutrients = {n["id"]: n for n in green["nutrients"]}
        self.assertAlmostEqual(nutrients["potassium_mg"]["amount"], 256.00001215934753)
        self.assertEqual(nutrients["potassium_mg"]["unit"], "mg")
        self.assertNotIn("carbohydrate_g", nutrients)
        self.assertAlmostEqual(nutrients["available_carbohydrate_g"]["amount"], 8.890000343322754)
        self.assertFalse(any("nova" in k or "fruits_vegetables" in k for k in nutrients))
        ambiguous = self.catalog.search("0000105000042")["foods"][0]
        self.assertTrue(all(n["amount"] is None for n in ambiguous["nutrients"]))
        self.assertEqual(self.catalog.search("0000111301201")["foods"], [])


class DiaryTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.diary = Diary(Path(self.tmp.name) / "diary.db")

    def test_owner_scope_cas_conflicts_replay_and_tombstones(self):
        change = day_mutation()
        first = self.diary.sync("a", "phone", 0, [change])
        self.assertEqual(first["applied"][0]["record"]["revision"], 1)
        self.assertEqual(self.diary.sync("b", "phone", 0, [])["changes"], [])
        self.assertEqual(self.diary.sync("a", "pc", 0, [change])["applied"], first["applied"])
        conflict = day_mutation(complete=False)
        response = self.diary.sync("a", "pc", 1, [conflict])
        self.assertEqual(response["conflicts"][0]["record"]["revision"], 1)
        deleted = {**day_mutation(revision=1), "deleted": True, "payload": {}}
        self.diary.sync("a", "phone", 1, [deleted])
        self.assertTrue(self.diary.sync("a", "pc", 1, [])["changes"][0]["deleted"])
        self.assertTrue(self.diary.export("a")[0]["deleted"])
        with self.assertRaises(IdentityReuse):
            self.diary.sync("a", "phone", 0, [{**change, "payload": {"date": change["id"], "complete": False}}])

    def test_partial_pages_never_skip_unseen_changes(self):
        from datetime import date, timedelta
        changes = [day_mutation((date(2025, 1, 1) + timedelta(days=i)).isoformat()) for i in range(205)]
        self.diary.sync("a", "phone", 0, changes)
        first = self.diary.sync("a", "pc", 0, [])
        self.assertEqual(len(first["changes"]), 200)
        self.assertEqual(first["cursor"], 200)
        self.assertTrue(first["hasMore"])
        # An already-seen record receives a new revision between pages.
        self.diary.sync("a", "phone", 205, [day_mutation(changes[0]["id"], 1, False)])
        second = self.diary.sync("a", "pc", first["cursor"], [])
        self.assertEqual(len(second["changes"]), 6)
        self.assertEqual(second["cursor"], 206)
        self.assertFalse(second["hasMore"])
        self.assertEqual(len({r["id"] for r in first["changes"] + second["changes"]}), 205)
        with self.assertRaises(InvalidCursor):
            self.diary.sync("b", "pc", 206, [])

    def test_byte_limited_page_cursor_does_not_skip_large_snapshots(self):
        # Protocol-only large strings, not user health data. Each mutation is below 2 MiB.
        mutations = [{**day_mutation("2026-12-0" + str(i)), "payload": {"boundary": "x" * (1200 * 1024)}} for i in range(1, 4)]
        self.diary.sync("a", "phone", 0, mutations)
        first = self.diary.sync("a", "pc", 0, [])
        self.assertTrue(first["hasMore"])
        self.assertEqual(first["cursor"], 1)
        self.assertEqual(len(first["changes"]), 1)
        second = self.diary.sync("a", "pc", first["cursor"], [])
        self.assertEqual(second["cursor"], 2)
        third = self.diary.sync("a", "pc", second["cursor"], [])
        self.assertEqual(third["cursor"], 3)
        self.assertFalse(third["hasMore"])

    def test_batch_rollback_on_immutable_id_reuse(self):
        first = day_mutation()
        self.diary.sync("a", "pc", 0, [first])
        next_day = day_mutation("2026-12-02")
        with self.assertRaises(IdentityReuse):
            self.diary.sync("a", "pc", 1, [next_day, {**first, "deleted": True}])
        self.assertEqual(len(self.diary.export("a")), 1)

    def test_online_backup_restores_wal_state_and_receipts(self):
        change = day_mutation()
        self.diary.sync("a", "phone", 0, [change])
        backup = Path(self.tmp.name) / "backup.db"
        self.diary.backup(backup)
        restored = Diary(backup)
        self.assertEqual(restored.export("a"), self.diary.export("a"))
        self.assertEqual(restored.sync("a", "phone", 0, [change])["applied"][0]["record"]["revision"], 1)
        with self.assertRaises(FileExistsError):
            self.diary.backup(backup)


class SchemaSecurityTests(unittest.TestCase):
    def test_unknown_is_not_zero_units_must_match_and_nan_rejected(self):
        common = {"id": "iron_mg", "name": "Iron", "unit": "mg", "source": "label", "sourceVersion": "unit-test"}
        self.assertIsNone(NutrientValue(**common).amount)
        self.assertEqual(NutrientValue(**common, amount=0).amount, 0)
        for update in ({"unit": "g"}, {"amount": float("nan")}, {"amount": -1}, {"amount": "10"}, {"amount": True}):
            with self.assertRaises(ValidationError):
                NutrientValue(**{**common, **update})

    def test_confirm_requires_consumed_quantity_and_rejects_local_photo_path(self):
        item = {"id": uid(), "name": "Boundary test", "quantity": 0, "basisQuantity": 100, "basisUnit": "g", "nutrients": []}
        Meal(date="2026-12-01", time="12:00", items=[item])
        with self.assertRaises(ValidationError):
            Meal(date="2026-12-01", time="12:00", status="confirmed", items=[item])
        with self.assertRaises(ValidationError):
            Meal(date="2026-12-01", time="12:00", photos=[{"id": uid(), "sha256": "a" * 64, "mimeType": "image/png", "fileName": "/private/photo.png"}])
        with self.assertRaises(ValidationError):
            SyncRequest(deviceId="pc", owner="victim")

    def test_auth_verifies_project_revocation_and_owner(self):
        fake = types.ModuleType("firebase_admin")
        fake.initialize_app = mock.Mock(return_value=object())
        claims = {"sub": "allowed", "uid": "allowed", "aud": "fitness-app-b0d75",
                  "iss": "https://securetoken.google.com/fitness-app-b0d75"}
        fake.auth = types.SimpleNamespace(verify_id_token=mock.Mock(return_value=claims))
        with mock.patch.dict(sys.modules, {"firebase_admin": fake}):
            auth = FirebaseAuthenticator("fitness-app-b0d75", frozenset({"allowed"}))
            self.assertEqual(auth("Bearer protocol-test-token"), "allowed")
            self.assertTrue(fake.auth.verify_id_token.call_args.kwargs["check_revoked"])
            fake.auth.verify_id_token.return_value = {**claims, "sub": "other", "uid": "other"}
            with self.assertRaises(ServiceError) as error:
                auth("Bearer protocol-test-token")
            self.assertEqual(error.exception.status, 403)
            fake.auth.verify_id_token.return_value = {**claims, "aud": "another-project"}
            with self.assertRaises(ServiceError) as error:
                auth("Bearer protocol-test-token")
            self.assertEqual(error.exception.status, 401)
        with self.assertRaises(ServiceError) as error:
            FirebaseAuthenticator("fitness-app-b0d75", frozenset({"allowed"}))(None)
        self.assertEqual(error.exception.status, 401)


class RecognitionTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        path = Path(self.tmp.name)
        self.catalog, self.diary = public_catalog(path / "catalog.db"), Diary(path / "diary.db")
        self.extractor = mock.Mock()
        self.extractor.extract.return_value = Extraction(title="Protocol test", items=[Candidate(name="Шпинат", searchQuery="Spinach raw", quantity=50)])
        self.recognizer = Recognizer(self.catalog, self.diary, self.extractor, path / "model.lock", "test-extractor")

    def test_catalog_only_nutrients_cache_and_owner_isolation(self):
        request = RecognitionRequest(requestId=uid(), text="Protocol test")
        result = self.recognizer.recognize("a", request)
        self.assertEqual(result, self.recognizer.recognize("a", request))
        self.assertEqual(self.extractor.extract.call_count, 1)
        item = result["items"][0]
        self.assertTrue(item["estimated"])
        self.assertEqual(item["quantity"], 50)
        self.assertTrue(all(n["source"] == "usda" for n in item["nutrients"]))
        self.assertTrue(all(n["estimated"] for n in item["nutrients"]))
        direct = self.catalog.food(item["foodId"])
        self.assertTrue(all(not n["estimated"] for n in direct["nutrients"]))
        self.assertEqual([n["sourceVersion"] for n in item["nutrients"]], [n["sourceVersion"] for n in direct["nutrients"]])
        self.recognizer.recognize("b", request)
        self.assertEqual(self.extractor.extract.call_count, 2)
        with self.assertRaises(IdentityReuse):
            self.recognizer.recognize("a", request.model_copy(update={"text": "Different input"}))
        with self.diary.connect() as db:
            saved = db.execute("SELECT result FROM recognition_receipts LIMIT 1").fetchone()[0]
            self.assertNotIn('"data":', saved)

    def test_unit_mismatch_requires_explicit_quantity_and_unmatched_is_unknown(self):
        self.extractor.extract.return_value = Extraction(items=[Candidate(name="Шпинат", searchQuery="Spinach raw", quantity=1, basisUnit="unit"), Candidate(name="unmatched identity", searchQuery="notincatalogxyz", quantity=20)])
        result = self.recognizer.recognize("a", RecognitionRequest(requestId=uid(), text="Protocol test"))
        self.assertEqual(result["items"][0]["quantity"], 0)
        self.assertEqual(result["items"][1]["nutrients"], [])

    def test_text_label_requires_matching_numeric_unit_and_basis_evidence(self):
        item = Candidate(name="Label protocol test", quantity=2, basisUnit="unit", sourceType="supplement",
                         labelBasisQuantity=1, labelBasisUnit="unit", labelBasisEvidence="на 1 таблетку",
                         labelNutrients=[{"id": "vitamin_c_mg", "name": "Vitamin C", "amount": 10, "unit": "mg", "evidence": "C 10 мг"}])
        self.extractor.extract.return_value = Extraction(items=[item])
        result = self.recognizer.recognize("a", RecognitionRequest(requestId=uid(), text="C 10 мг на 1 таблетку"))
        self.assertEqual(result["items"][0]["basisQuantity"], 1)
        self.assertEqual(result["items"][0]["nutrients"][0]["source"], "label")
        item.labelNutrients[0].amount = 999
        with self.assertRaises(ServiceError):
            self.recognizer.recognize("a", RecognitionRequest(requestId=uid(), text="C 10 мг на 1 таблетку"))
        self.assertFalse(evidence_matches(400, "ug", "D 400 МЕ", nutrient_id="vitamin_d_ug"))
        self.assertFalse(evidence_matches(20, "ug", "A 20 мкг", nutrient_id="vitamin_a_rae_ug"))
        self.assertTrue(evidence_matches(20, "ug", "A 20 мкг RAE", nutrient_id="vitamin_a_rae_ug"))

    def test_busy_never_calls_model_and_hints_never_copy_quantities(self):
        self.recognizer._lock.acquire()
        try:
            with self.assertRaises(ServiceError) as error:
                self.recognizer.recognize("a", RecognitionRequest(requestId=uid(), text="Protocol test"))
            self.assertEqual(error.exception.code, "recognition_busy")
            self.extractor.extract.assert_not_called()
        finally:
            self.recognizer._lock.release()
        bounded = bounded_hints({"knownDishes": [{"name": "a" * 500, "ingredients": ["x" * 500] * 50, "quantity": 99, "nutrients": [1]}] * 40}, "")
        self.assertEqual(len(bounded["knownDishes"]), 8)
        self.assertEqual(len(bounded["knownDishes"][0]["ingredients"][0]), 60)
        self.assertNotIn("quantity", bounded["knownDishes"][0])

    def test_model_bounds_cannot_create_an_unsavable_cached_result(self):
        for quantity in (100001, float("nan")):
            with self.assertRaises(ValidationError):
                Candidate(name="boundary", quantity=quantity)
        with self.assertRaises(ValidationError):
            Extraction(title="x" * 301, items=[Candidate(name="boundary")])
        # An injected malformed catalogue/model value is also caught at the response boundary.
        candidate = Candidate.model_construct(name="boundary", searchQuery="Spinach raw", quantity=100001,
            basisUnit="g", sourceType="food", notes="", labelNutrients=[], labelBasisQuantity=None,
            labelBasisUnit=None, labelBasisEvidence=None)
        self.extractor.extract.return_value = Extraction.model_construct(title="boundary", items=[candidate], warnings=[])
        request = RecognitionRequest(requestId=uid(), text="protocol test")
        with self.assertRaises(ServiceError) as error:
            self.recognizer.recognize("a", request)
        self.assertEqual(error.exception.code, "recognition_invalid_result")
        with self.diary.connect() as db:
            self.assertEqual(db.execute("SELECT COUNT(*) FROM recognition_receipts").fetchone()[0], 0)

    def test_incomplete_model_output_is_recoverable_error(self):
        real_client = httpx.Client
        transport = httpx.MockTransport(lambda _r: httpx.Response(200, json={"done": True, "done_reason": "length", "message": {"content": "{}"}}))
        with mock.patch("server.nutrition.recognition.httpx.Client", side_effect=lambda **kw: real_client(transport=transport, **kw)):
            with self.assertRaises(ServiceError) as error:
                OllamaExtractor("http://127.0.0.1:11434", "test", 5).extract(RecognitionRequest(requestId=uid(), text="protocol test"))
        self.assertEqual(error.exception.code, "recognition_invalid_result")


class ArchiveTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.diary = Diary(Path(self.tmp.name) / "diary.db")
        self.raw, self.encoded = tiny_image()
        self.digest = hashlib.sha256(self.raw).hexdigest()
        self.request = ArchiveRequest(photoId=uid(), date="2026-12-01", sha256=self.digest, mimeType="image/png", data=self.encoded)

    def test_missing_config_preserves_original_and_never_calls_provider(self):
        settings = types.SimpleNamespace(archive_token=lambda owner: None)
        factory = mock.Mock()
        with self.assertRaises(ServiceError) as error:
            Archiver(settings, self.diary, factory).archive("a", self.request)
        self.assertEqual(error.exception.code, "archive_not_configured")
        factory.assert_not_called()

    def test_remote_failure_cannot_create_archive_receipt(self):
        disk = mock.Mock()
        disk.archive.side_effect = ServiceError(409, "archive_checksum_mismatch", "test")
        archiver = Archiver(types.SimpleNamespace(archive_token=lambda owner: "protocol-token"), self.diary, lambda token: disk)
        with self.assertRaises(ServiceError):
            archiver.archive("a", self.request)
        self.assertIsNone(self.diary.archive("a", self.request.photoId, self.digest))
        disk.archive.side_effect = None
        result = archiver.archive("a", self.request)
        self.assertEqual(result["status"], "archived")
        self.assertTrue(result["archivePath"].startswith("disk:/Fitness App/Питание/2026/12/01/"))
        self.assertEqual(disk.archive.call_args.args[1], self.raw)
        with self.assertRaises(IdentityReuse):
            self.diary.archive("a", self.request.photoId, "0" * 64)

    def test_yandex_upload_verifies_remote_sha_and_never_forwards_oauth_to_cdn(self):
        state = {"uploaded": False}
        def handler(request):
            if request.url.host == "cloud-api.yandex.net":
                self.assertEqual(request.headers.get("authorization"), "OAuth protocol-token")
                if request.method == "PUT":
                    return httpx.Response(201, json={})
                if request.url.path.endswith("/upload"):
                    return httpx.Response(200, json={"href": "https://uploader.disk.yandex.net/upload-test"})
                if state["uploaded"]:
                    return httpx.Response(200, json={"type": "file", "size": len(self.raw), "sha256": self.digest})
                return httpx.Response(404, json={})
            self.assertEqual(request.url.host, "uploader.disk.yandex.net")
            self.assertNotIn("authorization", request.headers)
            self.assertEqual(request.content, self.raw)
            state["uploaded"] = True
            return httpx.Response(201)
        real_client = httpx.Client
        with mock.patch("server.nutrition.archive.httpx.Client", side_effect=lambda **kw: real_client(transport=httpx.MockTransport(handler), **kw)):
            YandexDisk("protocol-token").archive("disk:/Fitness App/Питание/2026/12/01/photo.png", self.raw, "image/png", self.digest)
        self.assertTrue(state["uploaded"])

    def test_url_and_image_boundary_validation(self):
        for url in ("http://yandex.net/u", "https://yandex.net.evil.invalid/u", "https://yandex.net@127.0.0.1/u", "https://127.0.0.1/u", "https://yandex.net:444/u"):
            self.assertFalse(allowed_yandex_url(url))
        self.assertTrue(allowed_yandex_url("https://uploader44klg.disk.yandex.net/u"))
        self.assertEqual(decode_image(self.encoded, "image/png", 10000)[1], self.digest)
        with self.assertRaises(ServiceError):
            decode_image(self.encoded, "image/jpeg", 10000)
        with self.assertRaises(ServiceError):
            decode_image(self.encoded, "image/png", 1)
        with self.assertRaises(ServiceError):
            decode_image("not base64", "image/png", 10000)


class ApiTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.settings = Settings(Path(self.tmp.name), frozenset({"a"}))

    def test_production_without_auth_cannot_read_or_write(self):
        app = create_app(self.settings)
        client = TestClient(app)
        self.assertEqual(client.get("/healthz").status_code, 200)
        self.assertNotIn("sources", client.get("/healthz").json())
        for url in ("/v1/foods?q=spinach", "/v1/catalog/status"):
            self.assertEqual(client.get(url).status_code, 401)
        self.assertEqual(client.post("/v1/sync", json={"deviceId": "test"}).status_code, 401)

    def test_contract_errors_do_not_echo_private_text(self):
        client = TestClient(create_app(self.settings, authenticator=lambda _a: "a"))
        secret = "THIS_INPUT_MUST_NOT_APPEAR_IN_ERRORS"
        response = client.post("/v1/sync", json={"deviceId": "pc", "owner": secret})
        self.assertEqual(response.status_code, 422)
        self.assertNotIn(secret, response.text)
        self.assertIn("error", response.json())
        self.assertEqual(client.post("/v1/sync", content=b"{}", headers={"Content-Length": str(40 * 1024 * 1024)}).status_code, 413)
        self.assertEqual(client.post("/v1/sync", content=b"{}", headers={"Content-Encoding": "gzip"}).status_code, 415)
        self.assertEqual(client.get("/v1/foods?limit=500").status_code, 422)

    def test_csv_spreadsheet_text_is_escaped_while_numbers_stay_numeric(self):
        rows = [{"kind": "meal", "id": "=identifier", "revision": 1, "deleted": False, "payload": {
            "status": "confirmed", "date": "=date", "time": "12:00", "title": "@formula", "items": [{
                "id": "test", "name": "  +name", "sourceType": "food", "quantity": 50, "basisQuantity": 100,
                "basisUnit": "g", "nutrients": [{"id": "test_g", "unit": "g", "amount": 4.0,
                "source": "\t=source", "sourceVersion": "-version", "estimated": False}]}]}}]
        row = next(csv.DictReader(io.StringIO(export_csv(rows))))
        self.assertEqual(row["date"], "'=date")
        self.assertEqual(row["title"], "'@formula")
        self.assertEqual(row["item"], "'  +name")
        self.assertEqual(row["source"], "'\t=source")
        self.assertEqual(row["sourceVersion"], "'-version")
        self.assertEqual(row["quantity"], "50")
        self.assertEqual(row["consumedAmount"], "2.0")
        self.assertEqual(rows[0]["payload"]["title"], "@formula")  # JSON snapshot remains lossless

    def test_sync_json_contract_and_mirror_preserve_conflicting_edits(self):
        client = TestClient(create_app(self.settings, authenticator=lambda _a: "a"))
        mutation = day_mutation()
        value = client.post("/v1/sync", json={"deviceId": "phone", "cursor": 0, "mutations": [mutation]}).json()
        mirror = Mirror(Path(self.tmp.name) / "mirror.db")
        self.addCleanup(mirror.close)
        mirror.bind("https://test.invalid", "a")
        mirror.apply(value)
        mirror.apply(value)
        self.assertEqual(len(mirror.export()), 1)
        self.assertEqual(mirror.cursor, 1)
        with self.assertRaises(ValueError):
            mirror.bind("https://test.invalid", "another-owner")
        conflict = client.post("/v1/sync", json={"deviceId": "pc", "cursor": 1, "mutations": [day_mutation(complete=False)]}).json()
        self.assertTrue(conflict["conflicts"])
        self.assertTrue(mirror.export()[0]["payload"]["complete"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
