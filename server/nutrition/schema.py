"""Shared API v1 validation; arbitrary JSON cannot become a nutrient measurement."""
from __future__ import annotations

import re
import math
from datetime import date
from typing import Annotated, Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, ValidationError, field_validator, model_validator


class Model(BaseModel):
    model_config = ConfigDict(extra="forbid", allow_inf_nan=False, strict=True)


class NutrientValue(Model):
    id: str = Field(min_length=1, max_length=100, pattern=r"^[a-zA-Z0-9_:-]+$")
    name: str = Field(min_length=1, max_length=300)
    unit: str = Field(min_length=1, max_length=30)
    amount: float | None = Field(default=None, ge=0, le=1e10)
    source: str = Field(min_length=1, max_length=100)
    sourceVersion: str = Field(min_length=1, max_length=200)
    sourceUrl: str | None = Field(default=None, max_length=2000)
    estimated: bool = False

    @field_validator("unit")
    @classmethod
    def known_unit(cls, value):
        # USDA source units beyond mass (e.g. equivalents) are preserved, not converted.
        if not re.fullmatch(r"[A-Za-z0-9_µμ% /.\-]{1,30}", value):
            raise ValueError("invalid nutrient unit")
        return value

    @model_validator(mode="after")
    def canonical_units(self):
        suffixes = {"_kcal": "kcal", "_mg": "mg", "_ug": "ug", "_g": "g"}
        for suffix, expected in suffixes.items():
            if self.id.endswith(suffix) and self.unit != expected:
                raise ValueError("canonical nutrient ID and unit disagree")
        return self


class MealItem(Model):
    id: str = Field(min_length=1, max_length=100)
    name: str = Field(min_length=1, max_length=500)
    quantity: float = Field(ge=0, le=100000)
    basisQuantity: float = Field(gt=0, le=100000)
    basisUnit: Literal["g", "ml", "unit"]
    nutrients: list[NutrientValue] = Field(default_factory=list, max_length=600)
    sourceType: Literal["food", "supplement"] = "food"
    foodId: str | None = Field(default=None, max_length=300)
    estimated: bool = True
    notes: str = Field(default="", max_length=6000)

    @field_validator("id")
    @classmethod
    def item_uuid(cls, value):
        UUID(value)
        return value

    @field_validator("nutrients")
    @classmethod
    def unique_nutrients(cls, values):
        if len({v.id for v in values}) != len(values):
            raise ValueError("duplicate nutrient IDs")
        return values


    @model_validator(mode="after")
    def finite_scaling(self):
        for nutrient in self.nutrients:
            if nutrient.amount is not None and not math.isfinite(nutrient.amount * self.quantity / self.basisQuantity):
                raise ValueError("nutrient scaling overflow")
        return self


class PhotoReference(Model):
    id: str = Field(min_length=1, max_length=100)
    sha256: str = Field(pattern=r"^[a-f0-9]{64}$")
    mimeType: Literal["image/jpeg", "image/png", "image/webp"]
    archivePath: str | None = Field(default=None, max_length=1500)
    archiveStatus: Literal["local", "pending", "archived", "failed"] = "local"

    @field_validator("id")
    @classmethod
    def photo_uuid(cls, value):
        UUID(value)
        return value


class Meal(Model):
    date: str
    time: str = Field(pattern=r"^(?:[01][0-9]|2[0-3]):[0-5][0-9]$")
    title: str = Field(default="", max_length=300)
    text: str = Field(default="", max_length=12000)
    status: Literal["draft", "confirmed"] = "draft"
    items: list[MealItem] = Field(default_factory=list, max_length=100)
    photos: list[PhotoReference] = Field(default_factory=list, max_length=8)
    id: str | None = Field(default=None, max_length=100)
    createdAtMillis: int | None = Field(default=None, ge=0)
    updatedAtMillis: int | None = Field(default=None, ge=0)
    recognitionState: str | None = Field(default=None, max_length=80)
    recognitionMessage: str | None = Field(default=None, max_length=4000)

    @field_validator("date")
    @classmethod
    def iso_date(cls, value):
        if date.fromisoformat(value).isoformat() != value:
            raise ValueError("date must be YYYY-MM-DD")
        return value

    @model_validator(mode="after")
    def confirmed(self):
        if self.status == "confirmed" and (not self.items or any(item.quantity <= 0 for item in self.items)):
            raise ValueError("confirmed meals require positive quantities")
        if len({i.id for i in self.items}) != len(self.items):
            raise ValueError("duplicate meal items")
        if len({p.id for p in self.photos}) != len(self.photos):
            raise ValueError("duplicate meal photos")
        return self


class Day(Model):
    date: str
    complete: bool
    _iso_date = field_validator("date")(Meal.iso_date.__func__)


class RecipeRetentionFactor(Model):
    itemId: str = Field(min_length=1, max_length=100)
    nutrientId: str = Field(min_length=1, max_length=100, pattern=r"^[a-zA-Z0-9_:-]+$")
    factor: float = Field(ge=0, le=1)
    source: str = Field(min_length=1, max_length=500)

    @field_validator("source")
    @classmethod
    def nonblank_source(cls, value):
        if not value.strip():
            raise ValueError("retention factor requires a nonblank source")
        return value


class Recipe(Model):
    name: str = Field(min_length=1, max_length=500)
    items: list[MealItem] = Field(min_length=1, max_length=100)
    notes: str = Field(default="", max_length=8000)
    yieldGrams: float | None = Field(default=None, gt=0, le=100000)
    edibleFractions: dict[str, Annotated[float, Field(gt=0, le=1)]] = Field(default_factory=dict, max_length=100)
    retentionFactors: list[RecipeRetentionFactor] = Field(default_factory=list, max_length=600)
    isTemplate: bool = False

    @model_validator(mode="after")
    def valid_recipe(self):
        items = {item.id: item for item in self.items}
        if any(item.quantity <= 0 for item in self.items) or len(items) != len(self.items):
            raise ValueError("recipe requires unique items with positive quantities")
        if self.yieldGrams is None:
            if self.edibleFractions or self.retentionFactors:
                raise ValueError("recipe processing factors require a known yield")
        elif any(item.sourceType != "food" for item in self.items):
            raise ValueError("recipes with a known yield require food ingredients")
        if any(item_id not in items for item_id in self.edibleFractions):
            raise ValueError("edible fraction references an unknown ingredient")
        nutrients = {item.id: {nutrient.id for nutrient in item.nutrients} for item in self.items}
        seen = set()
        for retention in self.retentionFactors:
            if retention.itemId not in items or retention.nutrientId not in nutrients[retention.itemId]:
                raise ValueError("retention factor references an unknown ingredient nutrient")
            pair = (retention.itemId, retention.nutrientId)
            if pair in seen:
                raise ValueError("duplicate ingredient nutrient retention factor")
            seen.add(pair)
        return self


class AdaptivePolicy(Model):
    enabled: bool = False
    trendMinKgPerWeek: float | None = None
    trendMaxKgPerWeek: float | None = None
    stepKcal: float | None = Field(default=None, gt=0, le=3000)
    lowerAdjustmentKcal: float | None = Field(default=None, ge=-1500, le=1500)
    upperAdjustmentKcal: float | None = Field(default=None, ge=-1500, le=1500)
    reviewIntervalDays: int | None = Field(default=None, ge=1, le=365)

    @model_validator(mode="after")
    def explicit_rule(self):
        if self.enabled and any(value is None for value in (
                self.trendMinKgPerWeek, self.trendMaxKgPerWeek, self.stepKcal,
                self.lowerAdjustmentKcal, self.upperAdjustmentKcal, self.reviewIntervalDays)):
            raise ValueError("enabled adaptive policy requires every rule value")
        if (self.trendMinKgPerWeek is not None and self.trendMaxKgPerWeek is not None
                and self.trendMinKgPerWeek > self.trendMaxKgPerWeek):
            raise ValueError("adaptive trend bounds are reversed")
        if (self.lowerAdjustmentKcal is not None and self.upperAdjustmentKcal is not None
                and self.lowerAdjustmentKcal > self.upperAdjustmentKcal):
            raise ValueError("adaptive adjustment bounds are reversed")
        return self

    def require_context(self, goal, adjustments):
        if not self.enabled:
            return
        if ((goal == "maintain" and not self.trendMinKgPerWeek <= 0 <= self.trendMaxKgPerWeek)
                or (goal == "lose" and not self.trendMaxKgPerWeek < 0)
                or (goal == "gain" and not self.trendMinKgPerWeek > 0)):
            raise ValueError("adaptive trend interval disagrees with goal")
        if any(not self.lowerAdjustmentKcal <= value <= self.upperAdjustmentKcal for value in adjustments):
            raise ValueError("adjustment is outside the explicit adaptive policy bounds")


class AdaptiveEvidence(Model):
    windowStart: str
    windowEnd: str
    registeredEnergyDays: int = Field(ge=28, le=28)
    completeIntakeDays: int = Field(ge=28, le=28)
    estimatedIntakeDays: int = Field(ge=0, le=28)
    meanIntakeKcal: float = Field(ge=0, le=1e10)
    weightStartKg: float = Field(gt=0, le=500)
    weightEndKg: float = Field(gt=0, le=500)
    weightElapsedDays: float = Field(gt=0, le=28)
    weightTrendKgPerWeek: float
    weightStartDays: int = Field(ge=3, le=7)
    weightEndDays: int = Field(ge=3, le=7)
    weightSource: str = Field(min_length=1, max_length=100)
    trainingEpisodes: int = Field(ge=0, le=100000)
    trainingKnownDurationEpisodes: int = Field(ge=0, le=100000)
    trainingDays: int = Field(ge=0, le=28)
    trainingSecondsFirstWeek: float = Field(ge=0, le=1e9)
    trainingSecondsLastWeek: float = Field(ge=0, le=1e9)
    trainingEpisodesFirstWeek: int = Field(ge=0, le=100000)
    trainingEpisodesLastWeek: int = Field(ge=0, le=100000)
    _iso_dates = field_validator("windowStart", "windowEnd")(Meal.iso_date.__func__)

    @field_validator("weightSource")
    @classmethod
    def nonblank_weight_source(cls, value):
        if not value.strip():
            raise ValueError("weight source must be nonblank")
        return value

    @model_validator(mode="after")
    def complete_window(self):
        if (date.fromisoformat(self.windowEnd) - date.fromisoformat(self.windowStart)).days != 27:
            raise ValueError("adaptive evidence requires a 28-day inclusive window")
        if self.trainingKnownDurationEpisodes != self.trainingEpisodes:
            raise ValueError("adaptive evidence requires duration coverage for every training episode")
        return self


class TargetDecision(Model):
    date: str
    createdAtMillis: int = Field(ge=0)
    algorithmVersion: Literal["adaptive-v1"]
    goal: Literal["maintain", "lose", "gain"]
    policy: AdaptivePolicy
    previousAdjustmentKcal: float = Field(ge=-1500, le=1500)
    nextAdjustmentKcal: float = Field(ge=-1500, le=1500)
    baselineKcal: float = Field(gt=0, le=20000)
    previousTargetKcal: float = Field(gt=0, le=20000)
    nextTargetKcal: float = Field(gt=0, le=20000)
    inputFingerprint: str = Field(pattern=r"^[a-f0-9]{64}$")
    trainingCoverageConfirmed: Literal[True]
    evidence: AdaptiveEvidence
    _iso_date = field_validator("date")(Meal.iso_date.__func__)

    @field_validator("trainingCoverageConfirmed", mode="before")
    @classmethod
    def explicit_confirmation(cls, value):
        # Literal[True] alone also accepts numeric 1; the wire contract does not.
        if value is not True:
            raise ValueError("training coverage requires explicit true confirmation")
        return value

    @model_validator(mode="after")
    def confirmed_rule_snapshot(self):
        if not self.policy.enabled:
            raise ValueError("target decision requires an enabled complete policy snapshot")
        self.policy.require_context(self.goal, (self.previousAdjustmentKcal, self.nextAdjustmentKcal))
        delta = abs(self.nextAdjustmentKcal - self.previousAdjustmentKcal)
        # Match Android's computational roundoff allowance only. Trend and user
        # bounds retain their exact comparisons; no policy values are supplied.
        tolerance = max(1e-9, abs(self.policy.stepKcal) * 1e-12)
        if delta == 0 or (delta > self.policy.stepKcal and delta - self.policy.stepKcal > tolerance):
            raise ValueError("target decision must change the adjustment by at most the explicit step")
        def agrees(actual, expected):
            return math.isfinite(expected) and abs(actual - expected) <= max(1e-9, abs(expected) * 1e-12)

        for adjustment, target in ((self.previousAdjustmentKcal, self.previousTargetKcal),
                                   (self.nextAdjustmentKcal, self.nextTargetKcal)):
            expected = self.baselineKcal + adjustment
            if not 0 < expected <= 20000 or not agrees(target, expected):
                raise ValueError("target must equal baseline plus its adjustment")
        expected_rate = ((self.evidence.weightEndKg - self.evidence.weightStartKg) * 7
                         / self.evidence.weightElapsedDays)
        if not agrees(self.evidence.weightTrendKgPerWeek, expected_rate):
            raise ValueError("weight trend must agree with measured change and elapsed days")
        # Direction uses recomputed evidence, so a roundoff allowance cannot move
        # an in-range trend across a user's exact boundary and justify a step.
        if expected_rate > self.policy.trendMaxKgPerWeek:
            correct_direction = self.nextAdjustmentKcal < self.previousAdjustmentKcal
        elif expected_rate < self.policy.trendMinKgPerWeek:
            correct_direction = self.nextAdjustmentKcal > self.previousAdjustmentKcal
        else:
            correct_direction = False
        if not correct_direction:
            raise ValueError("adjustment direction must follow an out-of-range measured trend")
        if date.fromisoformat(self.date) <= date.fromisoformat(self.evidence.windowEnd):
            raise ValueError("target decision date must follow the evidence window")
        return self


class Profile(Model):
    energyKcal: float | None = Field(default=None, gt=0, le=20000)
    proteinG: float | None = Field(default=None, gt=0, le=2000)
    fatG: float | None = Field(default=None, gt=0, le=2000)
    carbohydrateG: float | None = Field(default=None, gt=0, le=10000)
    fiberG: float | None = Field(default=None, gt=0, le=1000)
    referenceProfile: Literal["none", "adult_male", "adult_female"] = "none"
    nutrientTargets: dict[str, float] = Field(default_factory=dict, max_length=600)
    goal: Literal["maintain", "lose", "gain"] = "maintain"
    energyAdjustmentKcal: float = Field(default=0, ge=-1500, le=1500)
    adaptivePolicy: AdaptivePolicy | None = None

    @field_validator("nutrientTargets")
    @classmethod
    def validate_targets(cls, values):
        for key, value in values.items():
            if not re.fullmatch(r"[a-zA-Z0-9_:-]{1,100}", key) or value <= 0 or value > 1e10:
                raise ValueError("invalid nutrient target")
        return values

    @model_validator(mode="after")
    def valid_adaptive_context(self):
        if self.adaptivePolicy is not None:
            self.adaptivePolicy.require_context(self.goal, (self.energyAdjustmentKcal,))
        return self


class Mutation(Model):
    mutationId: str
    kind: Literal["meal", "day", "recipe", "profile", "target_decision"]
    id: str = Field(min_length=1, max_length=100)
    baseRevision: int = Field(default=0, ge=0)
    deleted: bool = False
    payload: dict = Field(default_factory=dict)

    @field_validator("mutationId")
    @classmethod
    def mutation_uuid(cls, value):
        UUID(value)
        return value

    @model_validator(mode="after")
    def payload_type(self):
        if self.kind in ("meal", "recipe", "target_decision"):
            UUID(self.id)
        elif self.kind == "day":
            if date.fromisoformat(self.id).isoformat() != self.id:
                raise ValueError("day ID must be YYYY-MM-DD")
        elif self.id != "default":
            raise ValueError("profile ID must be default")
        if not self.deleted:
            {"meal": Meal, "day": Day, "recipe": Recipe, "profile": Profile,
             "target_decision": TargetDecision}[self.kind].model_validate(self.payload)
            if self.kind == "day" and self.payload["date"] != self.id:
                raise ValueError("day payload and ID disagree")
            if self.kind == "meal" and self.payload.get("id") not in (None, "", self.id):
                raise ValueError("meal payload and ID disagree")
        elif self.payload:
            # Tombstones may keep an exact valid snapshot for restoration, but never arbitrary content.
            {"meal": Meal, "day": Day, "recipe": Recipe, "profile": Profile,
             "target_decision": TargetDecision}[self.kind].model_validate(self.payload)
        return self


class SyncRequest(Model):
    deviceId: str = Field(min_length=1, max_length=150)
    cursor: int = Field(default=0, ge=0)
    mutations: list[Mutation] = Field(default_factory=list, max_length=2)


class ImageInput(Model):
    mimeType: Literal["image/jpeg", "image/png", "image/webp"]
    data: str = Field(min_length=1, max_length=28 * 1024 * 1024)


class RecognitionRequest(Model):
    requestId: str
    text: str = Field(default="", max_length=12000)
    images: list[ImageInput] = Field(default_factory=list, max_length=4)
    hints: dict | None = None
    _uuid = field_validator("requestId")(Mutation.mutation_uuid.__func__)

    @model_validator(mode="after")
    def nonempty(self):
        if not self.text.strip() and not self.images:
            raise ValueError("photo or text required")
        return self


class ArchiveRequest(ImageInput):
    photoId: str
    date: str
    sha256: str = Field(pattern=r"^[a-f0-9]{64}$")
    _uuid = field_validator("photoId")(Mutation.mutation_uuid.__func__)
    _date = field_validator("date")(Meal.iso_date.__func__)
