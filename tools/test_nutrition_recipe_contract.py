"""Recipe validation and sync regressions using explicitly synthetic fixtures.

Numbers, ingredient names, nutrient IDs and UUIDs below exercise contract bounds
only. They are not food-composition data, personal diary data, or a recognition
model benchmark. The server records recipe snapshots; it does not calculate a
cooked portion or convert ingredient units.
"""
from __future__ import annotations

import copy
import json
import sys
import tempfile
import unittest
from pathlib import Path
from uuid import UUID

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from pydantic import ValidationError

from server.nutrition.diary import Diary, IdentityReuse
from server.nutrition.schema import Mutation, Recipe, SyncRequest


def fixture_id(value):
    return str(UUID(int=value))


def nutrient(nutrient_id="protein_g", amount=1, unit="g"):
    return {"id": nutrient_id, "name": "Synthetic contract nutrient", "unit": unit,
            "amount": amount, "source": "contract-fixture", "sourceVersion": "recipe-contract-fixture-v1"}


def ingredient(value=1, **fields):
    return {"id": fixture_id(value), "name": "Synthetic ingredient fixture", "quantity": 100,
            "basisQuantity": 100, "basisUnit": "g", "nutrients": [nutrient()], **fields}


def recipe(**fields):
    return {"name": "Synthetic recipe fixture", "items": [ingredient()],
            "notes": "Contract fixture, not a nutritional or model-accuracy example.", **fields}


def retention(item_id=None, nutrient_id="protein_g", **fields):
    return {"itemId": item_id or fixture_id(1), "nutrientId": nutrient_id,
            "factor": 0.5, "source": "Explicit synthetic contract fixture", **fields}


def recipe_mutation(payload, **fields):
    return {"mutationId": fixture_id(10001), "kind": "recipe", "id": fixture_id(10002),
            "baseRevision": 0, "deleted": False, "payload": payload, **fields}


class RecipeContractTests(unittest.TestCase):
    def test_legacy_json_remains_valid_without_new_fields(self):
        for source_type in ("food", "supplement"):
            with self.subTest(source_type=source_type):
                payload = recipe(items=[ingredient(sourceType=source_type)])
                original = copy.deepcopy(payload)
                result = Recipe.model_validate(payload)
                self.assertIsNone(result.yieldGrams)
                self.assertEqual(result.edibleFractions, {})
                self.assertEqual(result.retentionFactors, [])
                self.assertIs(result.isTemplate, False)
                self.assertEqual(payload, original)

    def test_null_or_missing_yield_requires_empty_processing(self):
        for yield_fields in ({}, {"yieldGrams": None}):
            with self.subTest(yield_fields=yield_fields):
                Recipe.model_validate(recipe(**yield_fields, edibleFractions={}, retentionFactors=[], isTemplate=True))
                for processing in ({"edibleFractions": {fixture_id(1): 0.9}},
                                   {"retentionFactors": [retention()]}):
                    with self.subTest(processing=processing), self.assertRaises(ValidationError):
                        Recipe.model_validate(recipe(**yield_fields, **processing))
        for field in ("edibleFractions", "retentionFactors"):
            with self.subTest(null_collection=field), self.assertRaises(ValidationError):
                Recipe.model_validate(recipe(yieldGrams=100, **{field: None}))

    def test_known_yield_preserves_ingredient_units_and_unknown_amounts(self):
        items = [ingredient(1, quantity=125),
                 ingredient(2, quantity=250, basisUnit="ml",
                            nutrients=[nutrient("vitamin_c_mg", None, "mg")]),
                 ingredient(3, quantity=2, basisQuantity=1, basisUnit="unit")]
        payload = recipe(items=items, yieldGrams=300, edibleFractions={fixture_id(1): 0.8},
                         retentionFactors=[retention(fixture_id(2), "vitamin_c_mg", factor=0,
                                                     source="  Explicit fixture provenance  ")], isTemplate=True)
        original = copy.deepcopy(payload)
        result = Recipe.model_validate(payload)
        self.assertEqual([(i.quantity, i.basisQuantity, i.basisUnit) for i in result.items],
                         [(125, 100, "g"), (250, 100, "ml"), (2, 1, "unit")])
        self.assertIsNone(result.items[1].nutrients[0].amount)
        self.assertEqual(result.retentionFactors[0].source, "  Explicit fixture provenance  ")
        self.assertEqual(payload, original)

    def test_yield_is_strict_finite_positive_and_bounded(self):
        for value in (1e-9, 1, 100000):
            with self.subTest(valid=value):
                self.assertEqual(Recipe.model_validate(recipe(yieldGrams=value)).yieldGrams, value)
        for value in (0, -1, 100000.01, float("nan"), float("inf"), -float("inf"), True, False, "100"):
            with self.subTest(invalid=value), self.assertRaises(ValidationError):
                Recipe.model_validate(recipe(yieldGrams=value))

    def test_yield_requires_food_and_recipe_quantities_stay_positive(self):
        with self.assertRaises(ValidationError):
            Recipe.model_validate(recipe(yieldGrams=100, items=[ingredient(sourceType="supplement")]))
        for yield_fields in ({}, {"yieldGrams": 100}):
            for quantity in (0, -1, float("nan"), float("inf")):
                with self.subTest(yield_fields=yield_fields, quantity=quantity), self.assertRaises(ValidationError):
                    Recipe.model_validate(recipe(**yield_fields, items=[ingredient(quantity=quantity)]))
            with self.subTest(duplicate_items=yield_fields), self.assertRaises(ValidationError):
                Recipe.model_validate(recipe(**yield_fields, items=[ingredient(), ingredient()]))

    def test_edible_fractions_reference_existing_ingredient_ids(self):
        with self.assertRaises(ValidationError):
            Recipe.model_validate(recipe(yieldGrams=100, edibleFractions={fixture_id(999): 0.5}))
        with self.assertRaises(ValidationError):
            Recipe.model_validate(recipe(yieldGrams=100, edibleFractions={1: 0.5}))
        result = Recipe.model_validate(recipe(yieldGrams=100, edibleFractions={fixture_id(1): 0.5}))
        self.assertEqual(result.edibleFractions, {fixture_id(1): 0.5})

    def test_edible_fractions_are_strict_positive_finite_and_at_most_one(self):
        for value in (1e-9, 0.5, 1):
            with self.subTest(valid=value):
                Recipe.model_validate(recipe(yieldGrams=100, edibleFractions={fixture_id(1): value}))
        for value in (0, -0.1, 1.000001, float("nan"), float("inf"), -float("inf"),
                      True, False, "0.5", None):
            with self.subTest(invalid=value), self.assertRaises(ValidationError):
                Recipe.model_validate(recipe(yieldGrams=100, edibleFractions={fixture_id(1): value}))

    def test_edible_fraction_map_limit_is_one_hundred(self):
        items = [ingredient(value) for value in range(1, 101)]
        fractions = {item["id"]: 0.5 for item in items}
        self.assertEqual(len(Recipe.model_validate(recipe(items=items, yieldGrams=100,
                                                         edibleFractions=fractions)).edibleFractions), 100)
        with self.assertRaises(ValidationError) as raised:
            Recipe.model_validate(recipe(items=items, yieldGrams=100,
                                         edibleFractions={**fractions, fixture_id(101): 0.5}))
        self.assertTrue(any(error["loc"] == ("edibleFractions",) and error["type"] == "too_long"
                            for error in raised.exception.errors()))

    def test_retention_factors_are_strict_finite_and_include_zero_and_one(self):
        for value in (0, 0.5, 1):
            with self.subTest(valid=value):
                result = Recipe.model_validate(recipe(yieldGrams=100, retentionFactors=[retention(factor=value)]))
                self.assertEqual(result.retentionFactors[0].factor, value)
        for value in (-0.1, 1.000001, float("nan"), float("inf"), -float("inf"),
                      True, False, "0.5", None):
            with self.subTest(invalid=value), self.assertRaises(ValidationError):
                Recipe.model_validate(recipe(yieldGrams=100, retentionFactors=[retention(factor=value)]))

    def test_retention_provenance_is_nonblank_and_bounded_without_trimming(self):
        for value in ("x", "x" * 500, "  Fixture source  "):
            with self.subTest(valid_length=len(value)):
                result = Recipe.model_validate(recipe(yieldGrams=100, retentionFactors=[retention(source=value)]))
                self.assertEqual(result.retentionFactors[0].source, value)
        for value in ("", " \t\n", "\u2003", "x" * 501, None, 1):
            with self.subTest(invalid=value), self.assertRaises(ValidationError):
                Recipe.model_validate(recipe(yieldGrams=100, retentionFactors=[retention(source=value)]))

    def test_retention_references_a_nutrient_on_the_specified_ingredient(self):
        items = [ingredient(), ingredient(2, nutrients=[nutrient("vitamin_c_mg", None, "mg")])]
        for factor in (retention(fixture_id(999)), retention(nutrient_id="missing_nutrient"),
                       retention(nutrient_id="vitamin_c_mg")):
            with self.subTest(factor=factor), self.assertRaises(ValidationError):
                Recipe.model_validate(recipe(items=items, yieldGrams=100, retentionFactors=[factor]))
        result = Recipe.model_validate(recipe(items=items, yieldGrams=100,
                                              retentionFactors=[retention(fixture_id(2), "vitamin_c_mg", factor=0)]))
        self.assertIsNone(result.items[1].nutrients[0].amount)

    def test_retention_pairs_are_unique_but_nutrient_ids_can_repeat_across_items(self):
        factors = [retention(), retention(fixture_id(2))]
        payload = recipe(items=[ingredient(), ingredient(2)], yieldGrams=100, retentionFactors=factors)
        self.assertEqual(len(Recipe.model_validate(payload).retentionFactors), 2)
        for duplicate in (retention(), retention(factor=1, source="Another synthetic fixture source")):
            with self.subTest(duplicate=duplicate), self.assertRaises(ValidationError):
                Recipe.model_validate({**payload, "retentionFactors": [*factors, duplicate]})

    def test_retention_list_limit_is_six_hundred(self):
        # Synthetic IDs populate the boundary; these are not claimed real nutrients.
        values = [nutrient("fixture_nutrient_" + str(index)) for index in range(600)]
        items = [ingredient(nutrients=values), ingredient(2)]
        factors = [retention(nutrient_id=value["id"]) for value in values]
        result = Recipe.model_validate(recipe(items=items, yieldGrams=100, retentionFactors=factors))
        self.assertEqual(len(result.retentionFactors), 600)
        with self.assertRaises(ValidationError) as raised:
            Recipe.model_validate(recipe(items=items, yieldGrams=100,
                                         retentionFactors=[*factors, retention(fixture_id(2))]))
        self.assertTrue(any(error["loc"] == ("retentionFactors",) and error["type"] == "too_long"
                            for error in raised.exception.errors()))

    def test_template_flag_is_strict_boolean(self):
        self.assertIs(Recipe.model_validate(recipe()).isTemplate, False)
        for value in (True, False):
            with self.subTest(valid=value):
                self.assertIs(Recipe.model_validate(recipe(isTemplate=value)).isTemplate, value)
        for value in (None, 0, 1, "true", "false"):
            with self.subTest(invalid=value), self.assertRaises(ValidationError):
                Recipe.model_validate(recipe(isTemplate=value))

    def test_extra_fields_and_body_owners_remain_forbidden(self):
        for field in ("owner", "cookedPortionGrams", "unknownField"):
            with self.subTest(field=field), self.assertRaises(ValidationError):
                Recipe.model_validate(recipe(**{field: "untrusted-fixture-value"}))
        with self.assertRaises(ValidationError):
            Recipe.model_validate(recipe(yieldGrams=100,
                                         retentionFactors=[retention(owner="untrusted-fixture-owner")]))
        with self.assertRaises(ValidationError):
            Mutation.model_validate(recipe_mutation(recipe(), owner="untrusted-fixture-owner"))

    def test_sync_preserves_raw_payload_defaults_and_mutation_identity(self):
        payloads = [recipe(), recipe(yieldGrams=90, edibleFractions={fixture_id(1): 1},
                                    retentionFactors=[retention(factor=0, source="  Fixture provenance  ")],
                                    isTemplate=True)]
        for payload in payloads:
            with self.subTest(processed="yieldGrams" in payload), tempfile.TemporaryDirectory() as directory:
                original = json.dumps(payload, sort_keys=True)
                raw = recipe_mutation(payload)
                request = SyncRequest.model_validate({"deviceId": "contract-fixture-device", "mutations": [raw]})
                mutation = request.mutations[0].model_dump()
                self.assertEqual(json.dumps(mutation["payload"], sort_keys=True), original)
                self.assertEqual(json.dumps(payload, sort_keys=True), original)
                diary = Diary(Path(directory) / "fixture-diary.db")
                first = diary.sync("fixture-owner", request.deviceId, 0, [mutation])
                self.assertEqual(json.dumps(first["applied"][0]["record"]["payload"], sort_keys=True), original)
                repeated = SyncRequest.model_validate({"deviceId": request.deviceId, "mutations": [raw]})
                replay = diary.sync("fixture-owner", request.deviceId, 0,
                                    [repeated.mutations[0].model_dump()])
                self.assertEqual(replay["applied"], first["applied"])
                self.assertEqual(diary.sync("another-fixture-owner", "fixture-device", 0, [])["changes"], [])
                if "yieldGrams" not in payload:
                    changed = copy.deepcopy(raw)
                    changed["payload"]["isTemplate"] = False
                    valid_change = Mutation.model_validate(changed).model_dump()
                    with self.assertRaises(IdentityReuse):
                        diary.sync("fixture-owner", request.deviceId, 0, [valid_change])

    def test_tombstones_preserve_empty_or_valid_snapshots_and_validate_processing(self):
        for payload in ({}, recipe(), recipe(yieldGrams=100, retentionFactors=[retention()])):
            with self.subTest(payload=payload):
                original = json.dumps(payload, sort_keys=True)
                result = Mutation.model_validate(recipe_mutation(payload, deleted=True))
                self.assertEqual(json.dumps(result.payload, sort_keys=True), original)
        with self.assertRaises(ValidationError):
            Mutation.model_validate(recipe_mutation(recipe(retentionFactors=[retention()]), deleted=True))


if __name__ == "__main__":
    unittest.main(verbosity=2)
