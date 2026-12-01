# Nutrition API v1

All field names are camelCase. All protected endpoints use `Authorization: Bearer <Firebase ID token>`; the server derives the owner from the verified token and checks the configured allowed owner(s). No owner supplied in a body is trusted. Firebase project is configured server-side. Client base URL must be HTTPS. Deployment uses the existing private tunnel, not an unauthenticated public endpoint. Server data directory is outside Git.

## Nutrient and food snapshots

`NutrientValue`: `id: String`, `name: String`, `unit: String` (`kcal`, `g`, `mg`, `ug` or an explicitly supported other unit), `amount: Double?`, `source: String`, `sourceVersion: String`, `sourceUrl: String?`, `estimated: Boolean=false`.

Amounts are for the item's `basisQuantity` in `basisUnit`. Null/missing is unknown, explicit zero is known zero. Never sum values with inconsistent units or equivalent total/components. Canonical IDs for common nutrients: `energy_kcal`, `protein_g`, `fat_g`, `carbohydrate_g`, `fiber_g`, `sugars_g`, `starch_g`, `saturated_fat_g`, `monounsaturated_fat_g`, `polyunsaturated_fat_g`, `cholesterol_mg`, `calcium_mg`, `iron_mg`, `magnesium_mg`, `phosphorus_mg`, `potassium_mg`, `sodium_mg`, `zinc_mg`, `copper_mg`, `manganese_mg`, `selenium_ug`, `iodine_ug`, `vitamin_a_rae_ug`, `vitamin_c_mg`, `vitamin_d_ug`, `vitamin_e_mg`, `vitamin_k_ug`, `thiamin_mg`, `riboflavin_mg`, `niacin_mg`, `pantothenic_acid_mg`, `vitamin_b6_mg`, `biotin_ug`, `folate_dfe_ug`, `folate_total_ug`, `folic_acid_ug`, `vitamin_b12_ug`, `choline_mg`. Others keep source IDs such as `usda_1210` and their actual names/units. For energy choose one preferred available expression; preserve alternatives in catalog observations, not as additional energy to sum. No implicit form conversions (e.g. RAE, DFE, IU).

`Food`: `id: String` (source-scoped, e.g. usda:12345), `name: String`, `source: String`, `sourceVersion: String`, `sourceUrl: String`, `license: String`, `basisQuantity: Double=100`, `basisUnit: String=g`, `nutrients: List<NutrientValue>`, optional `brand`, `barcode`.

`MealItem`: `id: String` (UUID), `name: String`, `quantity: Double`, `basisQuantity: Double`, `basisUnit: String` (`g`, `ml`, `unit`), `nutrients: List<NutrientValue>`, `sourceType: String` (`food` or `supplement`), `foodId: String?`, `estimated: Boolean`, `notes: String`.

`PhotoReference`: `id`, `sha256`, `mimeType`, `archivePath?`, `archiveStatus` (`local`, `pending`, `archived`, `failed`). Local device path MUST NOT be synced. Photos live in app-private owner-scoped files, not as database BLOBs. Remote receives image content transiently only for recognition/archive.

`Meal`: `date: String` (ISO local calendar date), `time: String` (HH:mm), `title: String`, `text: String`, `status: String` (`draft`, `confirmed`), `items: List<MealItem>`, `photos: List<PhotoReference>`. Unknown quantities can remain in recognition candidates, but must be positive finite to confirm. A confirmed meal must have at least one item. Persist the snapshot; later catalog updates never silently recalculate history.

`Day`: `date`, `complete: Boolean`. Key=id=date.
`Recipe`: `name`, `items: List<MealItem>`, `notes`, plus the optional processing/template fields described below. Recipe values are editable snapshots copied to a meal; repeated use does not rewrite old meals.
`Profile`: key=id=default. Optional nullable manual `energyKcal`, `proteinG`, `fatG`, `carbohydrateG`, `fiberG`; `referenceProfile` (`none`, `adult_male`, `adult_female`), `nutrientTargets` object id -> numeric; `goal` (`maintain`, `lose`, `gain`), `energyAdjustmentKcal` numeric (default 0); optional nullable `adaptivePolicy` described below. Reference age band must be displayed; start referenceProfile=none until selected. Local display preferences need not sync.

Carbohydrate semantics: `carbohydrate_g` is total/by-difference (USDA 1005); OFF net carbohydrates use `available_carbohydrate_g`. Display which definition is present and never silently sum or interchange them.

## Recipe

The existing `{name, items, notes}` JSON remains valid. A recipe has 1–100 ingredients with unique item UUIDs and positive finite quantities. These additional fields are optional:

| Field | Contract |
| --- | --- |
| `yieldGrams` | Nullable finite number, `0 < value <= 100000`; omitted means unknown. This is the known total cooked yield in grams. |
| `edibleFractions` | Object mapping existing ingredient `itemId` to a finite fraction `0 < factor <= 1`; at most 100 entries, default empty object. |
| `retentionFactors` | List of at most 600 `{itemId, nutrientId, factor, source}` records; default empty list. Each finite `factor` is in `[0, 1]`; `source` must be a nonblank string of at most 500 characters. |
| `isTemplate` | Strict Boolean, default `false`. |

Without a known `yieldGrams` (omitted or `null`), both processing collections must be empty. With a known yield, every ingredient must have `sourceType=food`; the ingredient quantities remain positive. Every edible-fraction key must reference an ingredient in this recipe. Each retention record must reference a nutrient present on its specified ingredient, and each `(itemId, nutrientId)` pair must be unique. The same nutrient ID may have separate factors on different ingredients. A referenced nutrient may have an unknown (`null`) amount; specifying a factor, including zero, does not turn it into a known measurement.

Ingredient `quantity`, `basisQuantity`, `basisUnit` (`g`, `ml`, `unit`) and nutrient snapshots retain their original meaning. The server does not convert milliliters or units to grams, calculate a cooked portion, or replace source observations. Cooked-portion calculation belongs to the Android helper using the explicitly supplied yield and processing factors.

Recipe validation must preserve the original mutation `payload` without inserting omitted default fields, normalizing its numbers, or trimming provenance text. Exact retry identity therefore remains stable for legacy clients, and explicitly adding a default field is still a changed request under the same mutation ID. Empty tombstones remain empty; retained recipe snapshots are validated by the same rules. Extra fields remain forbidden at recipe and retention-record levels. Ownership continues to come from the verified Firebase token, never a recipe/body field.

## Adaptive targets and confirmed decisions

The existing profile JSON remains valid. An absent or `null` `adaptivePolicy` disables adaptation. A policy is an explicit user rule; its numeric values have no inferred defaults. Protocol ranges validate the representation of the configured rule.

| Policy field | Contract |
| --- | --- |
| `enabled` | Strict Boolean, default `false`. |
| `trendMinKgPerWeek`, `trendMaxKgPerWeek` | Nullable finite numbers, default `null`. When both are supplied, minimum must not exceed maximum. |
| `stepKcal` | Nullable finite number, `0 < value <= 3000`, default `null`. |
| `lowerAdjustmentKcal`, `upperAdjustmentKcal` | Nullable finite numbers in `[-1500, 1500]`, default `null`. When both are supplied, lower must not exceed upper. |
| `reviewIntervalDays` | Nullable strict integer in `[1, 365]`, default `null`. |

An enabled policy requires all six numeric fields. The current profile `energyAdjustmentKcal` must lie within its inclusive adjustment bounds. The trend interval must agree with `goal`: `maintain` includes zero; `lose` has a strictly negative maximum; `gain` has a strictly positive minimum. A disabled policy can retain a partial configuration; supplied values still satisfy their types, finite/range checks and ordering, while goal and current-adjustment compatibility apply when enabled.

Confirmed adjustment history uses a separate `target_decision` record with a UUID `id`. Its payload contains a complete policy and evidence snapshot, independent of the current profile. Disabling or changing a profile's policy leaves earlier decision snapshots valid. The Android UI creates a decision after explicit confirmation and computes the candidate from the configured rule. The server checks the snapshot's internal arithmetic and stores the original values; policy parameters remain user supplied.

| Decision field | Contract |
| --- | --- |
| `date` | Canonical `YYYY-MM-DD`, strictly after `evidence.windowEnd`. |
| `createdAtMillis` | Required strict integer, `>= 0`. |
| `algorithmVersion` | Exactly `"adaptive-v1"`. |
| `goal` | `maintain`, `lose` or `gain`. |
| `policy` | Required complete enabled policy snapshot, compatible with this decision's goal. |
| `previousAdjustmentKcal`, `nextAdjustmentKcal` | Required finite numbers in `[-1500, 1500]`, both within the snapshot's inclusive adjustment bounds. |
| `baselineKcal`, `previousTargetKcal`, `nextTargetKcal` | Required finite numbers, `0 < value <= 20000`. Each target must equal the baseline plus its corresponding adjustment, within computational roundoff. |
| `inputFingerprint` | Exactly 64 lowercase hexadecimal characters (SHA-256). |
| `trainingCoverageConfirmed` | Required literal Boolean `true`; numeric `1` is invalid. |
| `evidence` | Required object with the fields below. |

The next adjustment must differ from the previous adjustment. The absolute difference must be at most `policy.stepKcal`; validation allows only computational roundoff of `max(1e-9, abs(stepKcal) * 1e-12)` above that step. Trend and adjustment bounds keep their exact comparisons. A step may be shortened by the user's adjustment bound.

The expected previous/next targets are `baselineKcal + previousAdjustmentKcal` and `baselineKcal + nextAdjustmentKcal`; both computed results must also be finite and in `(0, 20000]`. The expected weight trend is `(weightEndKg - weightStartKg) * 7 / weightElapsedDays` and must be finite. Each stored arithmetic result must differ from its expected result by at most `max(1e-9, abs(expected) * 1e-12)`. The step direction is checked against the **recomputed** weight trend: above the policy maximum requires a lower adjustment; below the minimum requires a higher adjustment; inside the inclusive interval permits no decision. The roundoff allowance cannot move an in-range trend across a user's boundary to justify a step. Validation preserves the supplied payload after these checks.

| Evidence field | Contract |
| --- | --- |
| `windowStart`, `windowEnd` | Required canonical dates; `windowEnd - windowStart` is exactly 27 calendar days, making a 28-day inclusive window. |
| `registeredEnergyDays`, `completeIntakeDays` | Required strict integers, each exactly `28`. |
| `estimatedIntakeDays` | Required strict integer in `[0, 28]`. |
| `meanIntakeKcal` | Required finite number in `[0, 1e10]`; explicit zero remains zero. |
| `weightStartKg`, `weightEndKg` | Required finite numbers, `0 < value <= 500`. |
| `weightElapsedDays` | Required finite number, `0 < value <= 28`. |
| `weightTrendKgPerWeek` | Required finite number. |
| `weightStartDays`, `weightEndDays` | Required strict integers in `[3, 7]`. |
| `weightSource` | Required nonblank string of at most 100 characters; validation preserves its text. |
| `trainingEpisodes`, `trainingKnownDurationEpisodes` | Required strict integers in `[0, 100000]`; the two counts must be equal. |
| `trainingDays` | Required strict integer in `[0, 28]`. |
| `trainingSecondsFirstWeek`, `trainingSecondsLastWeek` | Required finite numbers in `[0, 1e9]`. |
| `trainingEpisodesFirstWeek`, `trainingEpisodesLastWeek` | Required strict integers in `[0, 100000]`. |

All profile, policy, decision and evidence objects forbid extra fields. Runtime `localOwnerId` and `localVersion` are excluded from JSON. Ownership comes from verified Firebase authentication; the existing mutation `baseRevision` protects the owner-scoped profile and decision records. Decisions use the ordinary versioned storage protocol; the Android UI exposes creation and history, and the server does not claim an append-only ledger.

Validation preserves the original mutation `payload`, including omitted/null fields, numeric representations and source text. It must not insert model defaults or serialize a normalized profile/decision back into that payload. An identical retry remains idempotent; adding an explicit default to an omitted field changes the request under the same mutation ID. Empty tombstones stay empty; nonempty retained snapshots use the same validation rules.

## Endpoints

`GET /healthz` -> minimal service/version without private counts. Other endpoints below require auth.
`GET /v1/catalog/status` -> `{sources:[{source,version,foodCount,license,sha256}],...}`.
`GET /v1/foods?q=...&limit=20` -> `{foods: List<Food>, hasMore: Boolean}`. Search may return all nutrient snapshots; limit bounded to 50.
`GET /v1/foods/{food_id}` -> Food (URL encode colon etc).

`POST /v1/sync` request:
`{deviceId: String, cursor: Long=0, mutations:[{mutationId: UUID, kind: meal|day|recipe|profile|target_decision, id: String, baseRevision: Long=0, deleted: Boolean=false, payload: object}]}`.
Response:
`{cursor: Long, hasMore: Boolean, applied:[{mutationId,record: Record}], conflicts:[{mutationId,record: Record?}], changes:[Record]}`.
Record: `{kind,id,revision:Long,deleted:Boolean,payload:object}`. Cursor follows monotonically increasing server change sequence scoped to owner; page at 200 records. Client retries same mutation ID only with identical request. Reusing an ID with different payload is a 409 error. CAS conflicts are explicit; never overwrite a dirty local record with a server update, preserve both and expose resolution. An applied mutation only clears dirty if the local generation is still the generation sent. Applied replies may be duplicated in changes; merge idempotently. Pull cursor must not skip unseen changes on partial page. Tombstones persist.

`POST /v1/recognize` request: `{requestId: UUID,text: String,images:[{mimeType: image/jpeg|image/png|image/webp,data: base64}], hints?: object}`. At most 4 images, 12 MiB decoded total, text bounded. Response `{requestId,title,items:List<MealItem>,warnings:List<String>,model:String,elapsedMs:Long}`. All model-derived candidates are estimates; model may translate to an English catalog search phrase separately. Match candidate foods through catalog; never fabricate micronutrients. Only explicitly read label values can supply nutrients, provenance=label with quoted original text/evidence. Unknown/uncertain portions remain editable candidates (quantity can be 0 in drafts only). One model call concurrently per nutrition service, bounded timeout/context/output. Busy/temporarily unavailable -> 503+Retry-After, persist local queue and retry. Idempotent result cache keyed owner/requestId/input hash, exclude raw image persistence; no arbitrary URLs/fetches/model tools. Images remain transient and discarded after response. Raw OCR/model data is untrusted. Label values must retain basis; never treat per-serving values as per100g. User confirms before diary totals. Malformed/incomplete model output -> explicit recoverable error, not silent zeros.

`POST /v1/photos/archive` request: `{photoId:UUID,date:YYYY-MM-DD,sha256:String,mimeType:String,data:base64}` -> `{photoId,archivePath,sha256,status:archived}` only after remote metadata/content checksum verification. Server uses per-owner configured Yandex OAuth reference from private config/environment, never body token; absent config -> 503 with actionable code `archive_not_configured`, phone preserves local original. Archive folder `Fitness App/Питание/YYYY/MM/DD`, filename UUID+hash suffix+extension, idempotent. Do not trust user paths or delete local originals. Numeric/text database stores photo references only.

## Errors

Responses use HTTP status + `{error:{code,message}}`. No raw exceptions/tokens in client errors. 400/422 validation, 401 unauthenticated, 403 wrong/disabled owner, 409 immutable request identity reuse, 413 too large, 429/503 temporary busy. Logs omit personal meal text/photo data and credentials. Production has no test/no-auth route.
