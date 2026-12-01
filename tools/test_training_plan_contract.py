"""Проверка ПК-контракта плана. Фикстуры обезличенные, ни одного реального расписания.

Запуск: python -X utf8 -m unittest tools/test_training_plan_contract.py
"""
import json
import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import training_plan_contract as c  # noqa: E402


def plan(tag):
    return {"title": f"План {tag}", "note": "",
            "days": [{"weekday": i, "morning": f"утро {tag}", "evening": ""} for i in range(1, 8)]}


class ContractTest(unittest.TestCase):
    def test_sha_matches_kotlin_reference(self):
        # То же число проверяет TrainingPlanContractTest.kt.
        self.assertEqual(c.sha256("foo"), "2c26b46b68ffc68ff99b453c1d30413413422d706483bfa0f98a5e886266e7ae")

    def test_encode_is_byte_exact(self):
        p = {"title": 'Т "q" \\ x', "note": "a\nb\u0001",
             "days": [{"weekday": i, "morning": "", "evening": "\t"} for i in range(1, 8)]}
        out = c.encode(p)
        self.assertTrue(out.startswith('{"schemaVersion":1,"title":"Т \\"q\\" \\\\ x","note":"a\\nb\\u0001","days":[{"weekday":1,'))
        self.assertIn('"evening":"\\t"}', out)

    def test_round_trip(self):
        p = plan("a")
        self.assertEqual(c.parse(c.encode(p)), p)
        f = c.to_fields("test-owner-a", 3, p, 7)
        rev, back, at, by = c.from_fields("test-owner-a", f)
        self.assertEqual((rev, back, at, by), (3, p, 7, "pc"))

    def test_days_sorted_and_trimmed(self):
        raw = json.dumps({"schemaVersion": 1, "title": "  X  ", "note": "",
                          "days": [{"weekday": 8 - i, "morning": " m ", "evening": ""} for i in range(1, 8)]})
        p = c.parse(raw)
        self.assertEqual([d["weekday"] for d in p["days"]], list(range(1, 8)))
        self.assertEqual(p["title"], "X")
        self.assertEqual(p["days"][0]["morning"], "m")

    def test_invalid_inputs(self):
        good = json.loads(c.encode(plan("a")))
        bad = [None, "not json", "[]", json.dumps({**good, "schemaVersion": 2}),
               json.dumps({**good, "schemaVersion": True}), json.dumps({**good, "title": " "}),
               json.dumps({**good, "title": "x" * 121}), json.dumps({**good, "note": 5}),
               json.dumps({**good, "days": good["days"][:6]}),
               json.dumps({**good, "days": good["days"][:6] + [good["days"][0]]}),
               json.dumps({**good, "days": [{**d, "weekday": 1.5} for d in good["days"]]}),
               json.dumps({**good, "days": [{k: v for k, v in d.items() if k != "evening"} for d in good["days"]]}),
               json.dumps({**good, "title": "a\tb"}),
               '{"schemaVersion":1,"schemaVersion":1,"title":"x","note":"","days":[]}',
               "x" * 70000]
        for raw in bad:
            with self.assertRaises(c.PlanInvalid, msg=str(raw)[:80]):
                c.parse(raw)

    def test_length_counts_utf16_units_like_kotlin(self):
        ok = json.dumps({**json.loads(c.encode(plan("a"))), "title": "😀" * 60}, ensure_ascii=False)
        too_long = json.dumps({**json.loads(c.encode(plan("a"))), "title": "😀" * 61}, ensure_ascii=False)
        c.parse(ok)
        with self.assertRaises(c.PlanInvalid):
            c.parse(too_long)

    def test_document_rejections(self):
        f = c.to_fields("test-owner-a", 2, plan("a"), 1)
        self.assertIsNone(c.from_fields("test-owner-a", None))
        for broken, owner in [({**f, "sha256": "bad"}, "test-owner-a"),
                              ({**f, "payloadJson": f["payloadJson"].replace("утро", "вечер")}, "test-owner-a"),
                              ({**f, "revision": 0}, "test-owner-a"),
                              ({**f, "schemaVersion": 2}, "test-owner-a"),
                              (f, "test-owner-b")]:
            with self.assertRaises(c.PlanInvalid):
                c.from_fields(owner, broken)


if __name__ == "__main__":
    unittest.main()
