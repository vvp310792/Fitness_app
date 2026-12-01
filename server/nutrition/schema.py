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

    @field_validator("nutrientTargets")
    @classmethod
    def validate_targets(cls, values):
        for key, value in values.items():
            if not re.fullmatch(r"[a-zA-Z0-9_:-]{1,100}", key) or value <= 0 or value > 1e10:
                raise ValueError("invalid nutrient target")
        return values


class Mutation(Model):
    mutationId: str
    kind: Literal["meal", "day", "recipe", "profile"]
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
        if self.kind in ("meal", "recipe"):
            UUID(self.id)
        elif self.kind == "day":
            if date.fromisoformat(self.id).isoformat() != self.id:
                raise ValueError("day ID must be YYYY-MM-DD")
        elif self.id != "default":
            raise ValueError("profile ID must be default")
        if not self.deleted:
            {"meal": Meal, "day": Day, "recipe": Recipe, "profile": Profile}[self.kind].model_validate(self.payload)
            if self.kind == "day" and self.payload["date"] != self.id:
                raise ValueError("day payload and ID disagree")
            if self.kind == "meal" and self.payload.get("id") not in (None, "", self.id):
                raise ValueError("meal payload and ID disagree")
        elif self.payload:
            # Tombstones may keep an exact valid snapshot for restoration, but never arbitrary content.
            {"meal": Meal, "day": Day, "recipe": Recipe, "profile": Profile}[self.kind].model_validate(self.payload)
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
