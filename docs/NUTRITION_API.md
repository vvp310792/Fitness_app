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
`Recipe`: `name`, `items: List<MealItem>`, `notes`. Recipe values are editable snapshots copied to a meal; repeated use does not rewrite old meals.
`Profile`: key=id=default. Optional nullable manual `energyKcal`, `proteinG`, `fatG`, `carbohydrateG`, `fiberG`; `referenceProfile` (`none`, `adult_male`, `adult_female`), `nutrientTargets` object id -> numeric; `goal` (`maintain`, `lose`, `gain`), `energyAdjustmentKcal` numeric (default 0). Reference age band must be displayed; start referenceProfile=none until selected. Local display preferences need not sync.

Carbohydrate semantics: `carbohydrate_g` is total/by-difference (USDA 1005); OFF net carbohydrates use `available_carbohydrate_g`. Display which definition is present and never silently sum or interchange them.

## Endpoints

`GET /healthz` -> minimal service/version without private counts. Other endpoints below require auth.
`GET /v1/catalog/status` -> `{sources:[{source,version,foodCount,license,sha256}],...}`.
`GET /v1/foods?q=...&limit=20` -> `{foods: List<Food>, hasMore: Boolean}`. Search may return all nutrient snapshots; limit bounded to 50.
`GET /v1/foods/{food_id}` -> Food (URL encode colon etc).

`POST /v1/sync` request:
`{deviceId: String, cursor: Long=0, mutations:[{mutationId: UUID, kind: meal|day|recipe|profile, id: String, baseRevision: Long=0, deleted: Boolean=false, payload: object}]}`.
Response:
`{cursor: Long, hasMore: Boolean, applied:[{mutationId,record: Record}], conflicts:[{mutationId,record: Record?}], changes:[Record]}`.
Record: `{kind,id,revision:Long,deleted:Boolean,payload:object}`. Cursor follows monotonically increasing server change sequence scoped to owner; page at 200 records. Client retries same mutation ID only with identical request. Reusing an ID with different payload is a 409 error. CAS conflicts are explicit; never overwrite a dirty local record with a server update, preserve both and expose resolution. An applied mutation only clears dirty if the local generation is still the generation sent. Applied replies may be duplicated in changes; merge idempotently. Pull cursor must not skip unseen changes on partial page. Tombstones persist.

`POST /v1/recognize` request: `{requestId: UUID,text: String,images:[{mimeType: image/jpeg|image/png|image/webp,data: base64}], hints?: object}`. At most 4 images, 12 MiB decoded total, text bounded. Response `{requestId,title,items:List<MealItem>,warnings:List<String>,model:String,elapsedMs:Long}`. All model-derived candidates are estimates; model may translate to an English catalog search phrase separately. Match candidate foods through catalog; never fabricate micronutrients. Only explicitly read label values can supply nutrients, provenance=label with quoted original text/evidence. Unknown/uncertain portions remain editable candidates (quantity can be 0 in drafts only). One model call concurrently per nutrition service, bounded timeout/context/output. Busy/temporarily unavailable -> 503+Retry-After, persist local queue and retry. Idempotent result cache keyed owner/requestId/input hash, exclude raw image persistence; no arbitrary URLs/fetches/model tools. Images remain transient and discarded after response. Raw OCR/model data is untrusted. Label values must retain basis; never treat per-serving values as per100g. User confirms before diary totals. Malformed/incomplete model output -> explicit recoverable error, not silent zeros.

`POST /v1/photos/archive` request: `{photoId:UUID,date:YYYY-MM-DD,sha256:String,mimeType:String,data:base64}` -> `{photoId,archivePath,sha256,status:archived}` only after remote metadata/content checksum verification. Server uses per-owner configured Yandex OAuth reference from private config/environment, never body token; absent config -> 503 with actionable code `archive_not_configured`, phone preserves local original. Archive folder `Fitness App/Питание/YYYY/MM/DD`, filename UUID+hash suffix+extension, idempotent. Do not trust user paths or delete local originals. Numeric/text database stores photo references only.

## Errors

Responses use HTTP status + `{error:{code,message}}`. No raw exceptions/tokens in client errors. 400/422 validation, 401 unauthenticated, 403 wrong/disabled owner, 409 immutable request identity reuse, 413 too large, 429/503 temporary busy. Logs omit personal meal text/photo data and credentials. Production has no test/no-auth route.
