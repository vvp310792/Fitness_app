"""Adaptive-rule wire/storage tests with explicitly synthetic boundary fixtures.

The numbers below exercise validation, floating-point roundoff and owner/CAS
semantics. They are not recommended targets, patient data, or model benchmarks.
The server stores confirmed snapshots; Android computes the explicit user rule.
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
from server.nutrition.schema import AdaptiveEvidence, AdaptivePolicy, Mutation, Profile, SyncRequest, TargetDecision


def fixture_id(value):
    return str(UUID(int=value))


def policy(**changes):
    return {"enabled": True, "trendMinKgPerWeek": -1, "trendMaxKgPerWeek": 1,
            "stepKcal": 25, "lowerAdjustmentKcal": -200, "upperAdjustmentKcal": 200,
            "reviewIntervalDays": 7, **changes}


def evidence(**changes):
    return {"windowStart": "2026-01-01", "windowEnd": "2026-01-28",
            "registeredEnergyDays": 28, "completeIntakeDays": 28, "estimatedIntakeDays": 0,
            "meanIntakeKcal": 101, "weightStartKg": 11, "weightEndKg": 17,
            "weightElapsedDays": 21, "weightTrendKgPerWeek": 2,
            "weightStartDays": 3, "weightEndDays": 3, "weightSource": "  Synthetic source fixture  ",
            "trainingEpisodes": 0, "trainingKnownDurationEpisodes": 0, "trainingDays": 0,
            "trainingSecondsFirstWeek": 0, "trainingSecondsLastWeek": 0,
            "trainingEpisodesFirstWeek": 0, "trainingEpisodesLastWeek": 0, **changes}


def decision(**changes):
    value = {"date": "2026-01-29", "createdAtMillis": 1, "algorithmVersion": "adaptive-v1",
            "goal": "maintain", "policy": policy(), "previousAdjustmentKcal": 0,
            "nextAdjustmentKcal": -25, "baselineKcal": 100, "previousTargetKcal": 100,
            "nextTargetKcal": 75, "inputFingerprint": "a" * 64,
            "trainingCoverageConfirmed": True, "evidence": evidence(), **changes}
    # Keep ordinary fixtures internally consistent; tests for contradictory
    # snapshots override the corresponding target explicitly.
    for adjustment, target in (("previousAdjustmentKcal", "previousTargetKcal"),
                               ("nextAdjustmentKcal", "nextTargetKcal")):
        if target not in changes and all(type(value[k]) in (int, float) for k in ("baselineKcal", adjustment)):
            value[target] = value["baselineKcal"] + value[adjustment]
    return value


def falling_evidence(**changes):
    return evidence(weightStartKg=17, weightEndKg=11, weightTrendKgPerWeek=-2, **changes)


def mutation(payload, kind="profile", number=10001, **changes):
    return {"mutationId": fixture_id(number), "kind": kind,
            "id": "default" if kind == "profile" else fixture_id(20001),
            "baseRevision": 0, "deleted": False, "payload": payload, **changes}


class AdaptiveContractTests(unittest.TestCase):
    def test_legacy_null_and_disabled_profiles_remain_valid(self):
        for payload in ({}, {"energyKcal": 100, "goal": "lose", "energyAdjustmentKcal": 10},
                        {"adaptivePolicy": None}, {"adaptivePolicy": {}},
                        {"adaptivePolicy": {"enabled": False}},
                        {"goal": "lose", "adaptivePolicy": {"stepKcal": 1,
                                                              "trendMinKgPerWeek": 1,
                                                              "lowerAdjustmentKcal": 100}}):
            with self.subTest(payload=payload):
                original = copy.deepcopy(payload)
                parsed = Profile.model_validate(payload)
                self.assertTrue(parsed.adaptivePolicy is None or not parsed.adaptivePolicy.enabled)
                self.assertEqual(original, payload)

    def test_enabled_policy_requires_all_six_explicit_values(self):
        for field in set(policy()) - {"enabled"}:
            for omitted in (True, False):
                with self.subTest(field=field, omitted=omitted), self.assertRaises(ValidationError):
                    value = policy()
                    if omitted:
                        del value[field]
                    else:
                        value[field] = None
                    AdaptivePolicy.model_validate(value)
        for value in (None, 0, 1, "true", "false"):
            with self.subTest(enabled=value), self.assertRaises(ValidationError):
                AdaptivePolicy.model_validate(policy(enabled=value))

    def test_disabled_policy_keeps_partial_values_but_validates_ranges_and_order(self):
        for field in set(policy()) - {"enabled"}:
            AdaptivePolicy.model_validate({"enabled": False, field: None})
        for fields in ({"stepKcal": 0}, {"stepKcal": 3000.01}, {"reviewIntervalDays": 0},
                       {"lowerAdjustmentKcal": -1500.01}, {"upperAdjustmentKcal": 1500.01},
                       {"trendMinKgPerWeek": 2, "trendMaxKgPerWeek": 1},
                       {"lowerAdjustmentKcal": 2, "upperAdjustmentKcal": 1}):
            with self.subTest(fields=fields), self.assertRaises(ValidationError):
                AdaptivePolicy.model_validate({"enabled": False, **fields})

    def test_policy_numbers_are_strict_finite_and_bounded(self):
        for field in ("trendMinKgPerWeek", "trendMaxKgPerWeek", "stepKcal",
                      "lowerAdjustmentKcal", "upperAdjustmentKcal"):
            for value in (True, False, "1", float("nan"), float("inf"), -float("inf")):
                with self.subTest(field=field, value=value), self.assertRaises(ValidationError):
                    AdaptivePolicy.model_validate({"enabled": False, field: value})
        for value in (1e-12, 3000):
            AdaptivePolicy.model_validate(policy(stepKcal=value))
        for value in (-1, 0, 3000.001):
            with self.subTest(step=value), self.assertRaises(ValidationError):
                AdaptivePolicy.model_validate(policy(stepKcal=value))
        for value in (1, 365):
            AdaptivePolicy.model_validate(policy(reviewIntervalDays=value))
        for value in (0, 366, 1.0, True, "7"):
            with self.subTest(interval=value), self.assertRaises(ValidationError):
                AdaptivePolicy.model_validate(policy(reviewIntervalDays=value))
        AdaptivePolicy.model_validate(policy(trendMinKgPerWeek=-1e308, trendMaxKgPerWeek=1e308,
                                             lowerAdjustmentKcal=-1500, upperAdjustmentKcal=1500))

    def test_enabled_goal_intervals_and_profile_adjustment_bounds(self):
        for goal, minimum, maximum in (("maintain", 0, 0), ("maintain", -1, 1),
                                        ("lose", -2, -1), ("gain", 1, 2)):
            Profile.model_validate({"goal": goal, "adaptivePolicy": policy(
                trendMinKgPerWeek=minimum, trendMaxKgPerWeek=maximum)})
        for goal, minimum, maximum in (("maintain", 1, 2), ("maintain", -2, -1),
                                        ("lose", -1, 0), ("gain", 0, 1)):
            with self.subTest(goal=goal, interval=(minimum, maximum)), self.assertRaises(ValidationError):
                Profile.model_validate({"goal": goal, "adaptivePolicy": policy(
                    trendMinKgPerWeek=minimum, trendMaxKgPerWeek=maximum)})
        bounds = policy(lowerAdjustmentKcal=-5, upperAdjustmentKcal=5)
        for adjustment in (-5, 0, 5):
            Profile.model_validate({"adaptivePolicy": bounds, "energyAdjustmentKcal": adjustment})
        for adjustment in (-5.000001, 5.000001):
            with self.subTest(adjustment=adjustment), self.assertRaises(ValidationError):
                Profile.model_validate({"adaptivePolicy": bounds, "energyAdjustmentKcal": adjustment})
        with self.assertRaises(ValidationError):
            Profile.model_validate({"adaptivePolicy": policy(lowerAdjustmentKcal=1, upperAdjustmentKcal=2)})

    def test_decision_requires_every_snapshot_field_and_enabled_policy(self):
        TargetDecision.model_validate(decision())
        for field in decision():
            value = decision()
            del value[field]
            with self.subTest(missing=field), self.assertRaises(ValidationError):
                TargetDecision.model_validate(value)
        for value in (None, {}, policy(enabled=False)):
            with self.subTest(policy=value), self.assertRaises(ValidationError):
                TargetDecision.model_validate(decision(policy=value))
        with self.assertRaises(ValidationError):
            TargetDecision.model_validate(decision(goal="lose"))

    def test_decision_numbers_are_finite_bounded_and_arithmetically_consistent(self):
        float_fields = ("previousAdjustmentKcal", "nextAdjustmentKcal", "baselineKcal",
                        "previousTargetKcal", "nextTargetKcal")
        for field in float_fields:
            for value in (None, True, "1", float("nan"), float("inf"), -float("inf")):
                with self.subTest(field=field, value=value), self.assertRaises(ValidationError):
                    TargetDecision.model_validate(decision(**{field: value}))
        for fields in ({"baselineKcal": 1e-12, "nextAdjustmentKcal": 1e-12, "evidence": falling_evidence()},
                       {"baselineKcal": 1e-12, "previousAdjustmentKcal": 1e-12, "nextAdjustmentKcal": 0},
                       {"baselineKcal": 20000},
                       {"baselineKcal": 20000, "previousAdjustmentKcal": -25, "nextAdjustmentKcal": 0,
                        "evidence": falling_evidence()}):
            TargetDecision.model_validate(decision(**fields))
        for field in ("baselineKcal", "previousTargetKcal", "nextTargetKcal"):
            for value in (0, -1, 20000.01):
                with self.subTest(field=field, value=value), self.assertRaises(ValidationError):
                    TargetDecision.model_validate(decision(**{field: value}))
        for value in (0, 1):
            TargetDecision.model_validate(decision(createdAtMillis=value))
        for value in (-1, 1.0, True, "1", None):
            with self.subTest(timestamp=value), self.assertRaises(ValidationError):
                TargetDecision.model_validate(decision(createdAtMillis=value))

    def test_targets_must_match_baseline_and_adjustment_with_only_roundoff(self):
        TargetDecision.model_validate(decision(previousTargetKcal=100 + 5e-10, nextTargetKcal=75 + 5e-10))
        for fields in ({"previousTargetKcal": 123}, {"nextTargetKcal": 321},
                       {"previousTargetKcal": 100 + 2e-9}, {"nextTargetKcal": 75 - 2e-9},
                       {"baselineKcal": 25, "nextTargetKcal": 1e-12},
                       {"baselineKcal": 20000, "nextAdjustmentKcal": 1e-9, "nextTargetKcal": 20000,
                        "evidence": falling_evidence()}):
            with self.subTest(fields=fields), self.assertRaises(ValidationError):
                TargetDecision.model_validate(decision(**fields))

    def test_recomputed_weight_rate_controls_direction_and_noop_interval(self):
        TargetDecision.model_validate(decision(evidence=evidence(weightTrendKgPerWeek=2 + 5e-10)))
        TargetDecision.model_validate(decision(nextAdjustmentKcal=25, evidence=falling_evidence()))
        for fields in ({"evidence": evidence(weightTrendKgPerWeek=-2)},
                       {"evidence": evidence(weightTrendKgPerWeek=2 + 2e-9)},
                       {"nextAdjustmentKcal": 25},
                       {"evidence": falling_evidence()},
                       {"evidence": evidence(weightEndKg=11, weightTrendKgPerWeek=0)},
                       {"policy": policy(trendMaxKgPerWeek=2),
                        "evidence": evidence(weightTrendKgPerWeek=2 + 5e-10)},
                       {"evidence": evidence(weightElapsedDays=1e-320, weightTrendKgPerWeek=1e308)}):
            with self.subTest(fields=fields), self.assertRaises(ValidationError):
                TargetDecision.model_validate(decision(**fields))

    def test_decision_step_bounds_clamping_and_roundoff_are_explicit(self):
        TargetDecision.model_validate(decision(previousAdjustmentKcal=-1500, nextAdjustmentKcal=1500,
            baselineKcal=2000, evidence=falling_evidence(),
            policy=policy(stepKcal=3000, lowerAdjustmentKcal=-1500, upperAdjustmentKcal=1500)))
        TargetDecision.model_validate(decision(previousAdjustmentKcal=1400, nextAdjustmentKcal=1500,
            evidence=falling_evidence(),
            policy=policy(stepKcal=300, lowerAdjustmentKcal=-1500, upperAdjustmentKcal=1500)))
        TargetDecision.model_validate(decision(previousAdjustmentKcal=0.1, nextAdjustmentKcal=0.3,
            policy=policy(stepKcal=0.2), evidence=falling_evidence()))
        TargetDecision.model_validate(decision(previousAdjustmentKcal=0, nextAdjustmentKcal=1e-12,
            policy=policy(stepKcal=1e-12), evidence=falling_evidence()))
        for fields in ({"nextAdjustmentKcal": 0}, {"nextAdjustmentKcal": -25.0001},
                       {"previousAdjustmentKcal": -1500.001}, {"nextAdjustmentKcal": 1500.001},
                       {"policy": policy(lowerAdjustmentKcal=-24)},
                       {"previousAdjustmentKcal": 0.1, "nextAdjustmentKcal": 0.300000002,
                        "policy": policy(stepKcal=0.2), "evidence": falling_evidence()},
                       {"previousAdjustmentKcal": 0, "nextAdjustmentKcal": 1.0000000001,
                        "policy": policy(stepKcal=1, lowerAdjustmentKcal=-1, upperAdjustmentKcal=1),
                        "evidence": falling_evidence()}):
            with self.subTest(fields=fields), self.assertRaises(ValidationError):
                TargetDecision.model_validate(decision(**fields))

    def test_evidence_dates_are_canonical_and_decision_follows_full_window(self):
        TargetDecision.model_validate(decision(date="2024-03-01", evidence=evidence(
            windowStart="2024-02-02", windowEnd="2024-02-29")))
        for field in ("windowStart", "windowEnd"):
            for value in ("20260101", "2026-1-01", "2026-02-30", "2026-01-01T00:00:00", 1, None):
                with self.subTest(field=field, value=value), self.assertRaises(ValidationError):
                    AdaptiveEvidence.model_validate(evidence(**{field: value}))
        for end in ("2026-01-27", "2026-01-29", "2025-12-31"):
            with self.subTest(end=end), self.assertRaises(ValidationError):
                AdaptiveEvidence.model_validate(evidence(windowEnd=end))
        for value in ("2026-01-28", "2026-01-01", "20260129", "2026-02-30", None):
            with self.subTest(decision_date=value), self.assertRaises(ValidationError):
                TargetDecision.model_validate(decision(date=value))

    def test_evidence_requires_every_field(self):
        for field in evidence():
            value = evidence()
            del value[field]
            with self.subTest(missing=field), self.assertRaises(ValidationError):
                AdaptiveEvidence.model_validate(value)

    def test_evidence_float_ranges_and_unknown_values(self):
        bounds = {"meanIntakeKcal": (0, 1e10, -1, 1e10 + 1),
                  "weightStartKg": (1e-12, 500, 0, 500.001),
                  "weightEndKg": (1e-12, 500, 0, 500.001),
                  "weightElapsedDays": (1e-12, 28, 0, 28.001),
                  "trainingSecondsFirstWeek": (0, 1e9, -1, 1e9 + 1),
                  "trainingSecondsLastWeek": (0, 1e9, -1, 1e9 + 1)}
        for field, (minimum, maximum, low, high) in bounds.items():
            for value in (minimum, maximum):
                AdaptiveEvidence.model_validate(evidence(**{field: value}))
            for value in (low, high):
                with self.subTest(field=field, value=value), self.assertRaises(ValidationError):
                    AdaptiveEvidence.model_validate(evidence(**{field: value}))
        for field in (*bounds, "weightTrendKgPerWeek"):
            for value in (None, True, "1", float("nan"), float("inf"), -float("inf")):
                with self.subTest(field=field, value=value), self.assertRaises(ValidationError):
                    AdaptiveEvidence.model_validate(evidence(**{field: value}))
        for value in (-1e308, 0, 1e308):
            AdaptiveEvidence.model_validate(evidence(weightTrendKgPerWeek=value))

    def test_evidence_integer_counts_are_strict_and_bounded(self):
        bounds = {"registeredEnergyDays": (28, 28), "completeIntakeDays": (28, 28),
                  "estimatedIntakeDays": (0, 28), "weightStartDays": (3, 7), "weightEndDays": (3, 7),
                  "trainingEpisodes": (0, 100000), "trainingKnownDurationEpisodes": (0, 100000),
                  "trainingDays": (0, 28), "trainingEpisodesFirstWeek": (0, 100000),
                  "trainingEpisodesLastWeek": (0, 100000)}
        for field, (minimum, maximum) in bounds.items():
            for value in (minimum, maximum):
                payload = evidence(**{field: value})
                if field in ("trainingEpisodes", "trainingKnownDurationEpisodes"):
                    payload["trainingEpisodes"] = payload["trainingKnownDurationEpisodes"] = value
                AdaptiveEvidence.model_validate(payload)
            for value in (minimum - 1, maximum + 1, float(minimum), True, str(minimum), None):
                with self.subTest(field=field, value=value), self.assertRaises(ValidationError):
                    AdaptiveEvidence.model_validate(evidence(**{field: value}))

    def test_training_confirmation_and_duration_coverage_cannot_be_inferred(self):
        TargetDecision.model_validate(decision(trainingCoverageConfirmed=True))
        for value in (False, 0, 1, 1.0, "true", None):
            with self.subTest(confirmation=value), self.assertRaises(ValidationError):
                TargetDecision.model_validate(decision(trainingCoverageConfirmed=value))
        for episodes, known in ((1, 0), (0, 1), (2, 1)):
            with self.subTest(episodes=episodes, known=known), self.assertRaises(ValidationError):
                AdaptiveEvidence.model_validate(evidence(trainingEpisodes=episodes, trainingKnownDurationEpisodes=known))

    def test_source_text_is_nonblank_bounded_and_preserved(self):
        for value in ("x", "x" * 100, "  Explicit source fixture  "):
            self.assertEqual(value, AdaptiveEvidence.model_validate(evidence(weightSource=value)).weightSource)
        for value in ("", " \t\n", "\u2003", "x" * 101, 1, None):
            with self.subTest(source=value), self.assertRaises(ValidationError):
                AdaptiveEvidence.model_validate(evidence(weightSource=value))

    def test_fingerprint_algorithm_goal_and_record_identity_are_strict(self):
        for value in ("a" * 63, "a" * 65, "A" * 64, "g" * 64, None, 1):
            with self.subTest(fingerprint=value), self.assertRaises(ValidationError):
                TargetDecision.model_validate(decision(inputFingerprint=value))
        for field, values in {"algorithmVersion": ("adaptive-v2", "", 1, None),
                              "goal": ("unknown", "LOSE", 1, None)}.items():
            for value in values:
                with self.subTest(field=field, value=value), self.assertRaises(ValidationError):
                    TargetDecision.model_validate(decision(**{field: value}))
        Mutation.model_validate(mutation(decision(), kind="target_decision"))
        for value in ("default", "not-a-uuid", ""):
            with self.subTest(record_id=value), self.assertRaises(ValidationError):
                Mutation.model_validate(mutation(decision(), kind="target_decision", id=value))

    def test_unknown_owner_runtime_and_photo_fields_are_forbidden_at_every_level(self):
        for field in ("owner", "localOwnerId", "localVersion", "token", "photos", "unknown"):
            for model, payload in ((Profile, {}), (AdaptivePolicy, policy()),
                                   (TargetDecision, decision()), (AdaptiveEvidence, evidence())):
                with self.subTest(model=model.__name__, field=field), self.assertRaises(ValidationError):
                    model.model_validate({**payload, field: "untrusted-fixture-value"})
        with self.assertRaises(ValidationError):
            SyncRequest.model_validate({"deviceId": "fixture-device", "owner": "untrusted-owner"})
        with self.assertRaises(ValidationError):
            Mutation.model_validate(mutation(decision(), kind="target_decision", owner="untrusted-owner"))
        with self.assertRaises(ValidationError):
            Profile.model_validate({"adaptivePolicy": policy(owner="untrusted-owner")})
        with self.assertRaises(ValidationError):
            TargetDecision.model_validate(decision(evidence=evidence(localVersion=1)))

    def test_sync_preserves_raw_payload_and_identical_retry_identity(self):
        cases = [("profile", {}), ("profile", {"adaptivePolicy": None}),
                 ("profile", {"adaptivePolicy": {"stepKcal": 1}}),
                 ("profile", {"energyKcal": 100, "adaptivePolicy": policy()}),
                 ("target_decision", decision())]
        for kind, payload in cases:
            with self.subTest(kind=kind, payload=payload), tempfile.TemporaryDirectory() as directory:
                original = json.dumps(payload, sort_keys=True)
                raw = mutation(payload, kind=kind)
                request = SyncRequest.model_validate({"deviceId": "fixture-device", "mutations": [raw]})
                validated = request.mutations[0].model_dump()
                self.assertEqual(original, json.dumps(payload, sort_keys=True))
                self.assertEqual(original, json.dumps(validated["payload"], sort_keys=True))
                diary = Diary(Path(directory) / "fixture-diary.sqlite3")
                first = diary.sync("fixture-owner", request.deviceId, 0, [validated])
                self.assertEqual(original, json.dumps(first["applied"][0]["record"]["payload"], sort_keys=True))
                replay = diary.sync("fixture-owner", request.deviceId, 0, [Mutation.model_validate(raw).model_dump()])
                self.assertEqual(first["applied"], replay["applied"])
                changed = copy.deepcopy(raw)
                if kind == "profile":
                    changed["payload"]["energyAdjustmentKcal"] = 0
                else:
                    changed["payload"]["baselineKcal"] = 100.0  # Int -> float is a changed raw payload.
                with self.assertRaises(IdentityReuse):
                    diary.sync("fixture-owner", request.deviceId, 0, [Mutation.model_validate(changed).model_dump()])

    def test_history_is_owner_scoped_versioned_and_independent_of_later_policy(self):
        with tempfile.TemporaryDirectory() as directory:
            diary = Diary(Path(directory) / "fixture-diary.sqlite3")
            profile_raw = mutation({"adaptivePolicy": policy()})
            decision_raw = mutation(decision(), kind="target_decision", number=10002)
            request = SyncRequest.model_validate({"deviceId": "fixture-device", "mutations": [profile_raw, decision_raw]})
            first = diary.sync("fixture-owner", request.deviceId, 0, [m.model_dump() for m in request.mutations])
            saved = next(entry["record"] for entry in first["applied"] if entry["record"]["kind"] == "target_decision")
            self.assertEqual([], diary.sync("another-fixture-owner", "fixture-device", 0, [])["changes"])
            for index, stale in enumerate((profile_raw, decision_raw)):
                stale = copy.deepcopy(stale)
                stale["mutationId"] = fixture_id(10100 + index)
                if stale["kind"] == "profile":
                    stale["payload"]["energyAdjustmentKcal"] = 1
                else:
                    stale["payload"]["createdAtMillis"] = 2
                result = diary.sync("fixture-owner", "stale-device", 0, [Mutation.model_validate(stale).model_dump()])
                self.assertEqual([], result["applied"])
                self.assertEqual(1, len(result["conflicts"]))
            changed_profile = Mutation.model_validate(mutation(
                {"goal": "lose", "adaptivePolicy": None}, number=10200, baseRevision=1)).model_dump()
            diary.sync("fixture-owner", "fixture-device", 0, [changed_profile])
            current = diary.sync("fixture-owner", "fixture-device", 0, [])["changes"]
            self.assertEqual(saved, next(row for row in current if row["kind"] == "target_decision"))
            self.assertIsNone(next(row for row in current if row["kind"] == "profile")["payload"]["adaptivePolicy"])

    def test_tombstones_allow_empty_or_valid_snapshots_without_defaults(self):
        for kind, payload in (("profile", {}), ("profile", {"adaptivePolicy": None}),
                              ("target_decision", {}), ("target_decision", decision())):
            with self.subTest(kind=kind, payload=payload):
                original = json.dumps(payload, sort_keys=True)
                parsed = Mutation.model_validate(mutation(payload, kind=kind, deleted=True))
                self.assertEqual(original, json.dumps(parsed.payload, sort_keys=True))
        with self.assertRaises(ValidationError):
            Mutation.model_validate(mutation(decision(trainingCoverageConfirmed=False), kind="target_decision", deleted=True))


if __name__ == "__main__":
    unittest.main(verbosity=2)
