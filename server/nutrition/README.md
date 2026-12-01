# Private Fitness Nutrition service

This is a separate service and separate databases. It does not migrate or modify the existing fitness/Firestore database. API contract: `docs/NUTRITION_API.md`. Python 3.11+; SQLite with FTS5; dedicated virtual environment.

## What is implemented

- Immutable, versioned USDA CSV ZIP and Open Food Facts JSONL(.gz)/Parquet ingestion, complete original nutrient observations, source URLs/licences/SHA-256, raw row provenance, portions and FTS search. Content-based food IDs stay stable when a catalogue is rebuilt in a different import order. Old diary snapshots do not change after an import.
- A separate private-reference importer for the public Russian FIC nutrition table. Its units and source defects are handled explicitly; this is not a digitization of the 2002/2007 books.
- Firebase **ID token** verification for project `fitness-app-b0d75`, revocation/disabled-user checks, explicit UID allowlist, and owner scope derived exclusively from the token. No production test/no-auth route.
- Owner-scoped optimistic-concurrency synchronization with immutable mutation receipts, tombstones, monotonic owner cursors, transactional rollback and bounded pull pages (200 records / 2 MiB) and at most two mutations per request, keeping replies below the phone's 8 MiB cap. A conflict does not overwrite a server revision. Phone outbox generations must be handled as documented in the API contract.
- A bounded, single-call-at-a-time Ollama extraction pipeline for photos, text and menu/label cards. It obtains nutrients from the catalogue or explicit quoted label observations. It does not generate missing micronutrients. Results remain estimates for user confirmation.
- An idempotent Yandex Disk archive. Originals remain on the phone. A successful archive response requires matching remote size/SHA-256, or a downloaded-byte SHA-256 if metadata omits it.
- HTTPS PC sync mirror, immutable edit submission with conflict receipts, lossless JSON export, nutrient-row CSV export and SQLite online diary backup.

## Isolated installation

Use a new directory, for example `/mnt/18T/claude_vvp/fitness_app/nutrition_service`, containing the `server` and relevant `tools` directories. Keep raw data, databases, environment files and credentials outside the code checkout. Do not reuse or modify MyNeuro's Python environment, Ollama settings, firewall, VPN or service units.

```sh
python3 -m venv .venv
.venv/bin/python -m pip install -r server/requirements-nutrition.txt
.venv/bin/python tools/test_nutrition_backend.py
```

The importer itself uses the Python standard library, except Parquet needs `pyarrow`. HTTP/API tests additionally use the service requirements. No pytest dependency is required.

Private data directory must be mode 0700. The CLI sets umask 0077. The service example also sets `UMask=0077`. Run as the existing authorized unprivileged account. Do not write secrets to the repository, APK, command line, logs or shell history.

Required environment:

| Variable | Meaning |
| --- | --- |
| `NUTRITION_DATA_DIR` | Private absolute directory containing `catalog.sqlite3`, `diary.sqlite3`, recognition lock. |
| `NUTRITION_ALLOWED_UIDS` | Explicit comma-separated Firebase UID allowlist. No wildcard, client-selected owner or automatic first-user registration. |
| `FITNESS_FIREBASE_JSON` | Optional existing BWS-provided service-account JSON; parsed only in process memory, checked against project, never logged. |
| `GOOGLE_APPLICATION_CREDENTIALS` | Private ADC/service-account path for Firebase Admin, unless an existing ADC environment already provides it. Must belong to the configured project and permit revocation checks. |
| `NUTRITION_FIREBASE_PROJECT` | Defaults to `fitness-app-b0d75`; a different value is rejected. |
| `NUTRITION_OLLAMA_URL` | Defaults to `http://127.0.0.1:11434`; only a fixed loopback URL is permitted. |
| `NUTRITION_OLLAMA_MODEL` | Defaults to `gemma4:26b`, the locally installed candidate. Model quality and actual latency require real-image acceptance tests. |
| `NUTRITION_MODEL_TIMEOUT` | Default 90 seconds; permitted 5–180. It bounds model HTTP inactivity; the reverse proxy/service should also enforce total request deadlines. |
| `NUTRITION_ARCHIVE_CONFIG` | Optional private JSON path mapping each authorized UID to its own OAuth token environment variable. Missing configuration yields `archive_not_configured`, never a fake success. |

Firebase verifies ID token signatures, issuer/audience/subject and revocation. A service-account **custom token** is not a client ID token. First exchange/sign in through the existing Firebase client SDK. Credential/network failures return 503, not unauthenticated access. Revocation checks require the Google Auth backend to be reachable.

Sources: [Firebase Admin ID token verification](https://firebase.google.com/docs/auth/admin/verify-id-tokens), [Ollama chat API](https://docs.ollama.com/api/chat).

## Network and service startup

Start loopback only behind the already authorized private HTTPS/tunnel endpoint:

```sh
.venv/bin/python -m server.nutrition serve --host 127.0.0.1 --port 8174
```

The CLI rejects wildcard/public IP binding. A non-loopback private IP requires both `--ssl-certfile` and `--ssl-keyfile`; the phone and PC must trust the certificate through normal TLS validation. There is no insecure client flag. Never expose Ollama or SQLite. The service does not create tunnels, open ports or change global network configuration. Authentication is still required over a private tunnel.

`deploy/fitness-nutrition.service` is a **template for a separate user service**, not an instruction to restart another service. Review the code, data and environment paths for the actual machine before installing. It is not auto-enabled by this repository. On systems without a user systemd session, a supervised foreground process or an operator-approved dedicated service is required.

The server disables access logs (query strings can contain food text), rejects compressed request bodies, bounds actual received bytes including chunked bodies, and returns sanitized errors. The reverse proxy must not log Authorization headers, request bodies, images or sensitive query strings. Route `/healthz` returns only service/version, not owner/count data. Production docs/OpenAPI routes are disabled.

One nutrition model call holds both a process lock and an OS file lock. No other Ollama/MyNeuro service is stopped or reconfigured. Calls use a bounded 16k context and 2300 output tokens; image uploads are limited to four images and 12 MiB decoded total. The phone should already orient, resize and strip image metadata before recognition. Archive originals may be up to 20 MiB; the service stores no image bytes. Remembered dishes sent as hints are restricted to names/ingredient names and eight candidates; they never supply historical amounts or nutrients.

## Import verified catalogues

Verify source SHA-256 independently before import. A USDA ZIP undergoes CRC verification before its transaction. The source edition is published only when its complete import transaction commits; interruptions roll it back. A repeated `(source, version, hash)` is a no-op, and reusing a version with different content is rejected. Old editions are retained. Higher source priority wins search for the same native source ID; existing diary snapshots remain unchanged.

Example corrected Foundation import:

```sh
.venv/bin/python -m server.nutrition import-usda \
  --catalog /PRIVATE_DATA/catalog.sqlite3 \
  --archive /RAW/FoodData_Central_foundation_food_csv_2026-10-29_v2.zip \
  --version Foundation-2026-10-29-v2-20261119 \
  --source-url 'https://fdc.nal.usda.gov/fdc-datasets/FoodData_Central_foundation_food_csv_2026-10-29.zip?v=20261119' \
  --sha256 c3158a5d1b758f56ef20ec76d93603d2bf872e739d51f5f3079e3ef46181351a \
  --priority 100
```

The full CSV ZIP uses the same `import-usda` command, its verified hash/version and default priority 0. Importing SR Legacy separately is useful for a small operational catalogue; the complete archive includes SR Legacy, so duplicate native IDs are deduplicated in search while their source editions remain preserved.

```sh
.venv/bin/python -m server.nutrition import-off \
  --catalog /PRIVATE_DATA/catalog.sqlite3 --archive /RAW/food.parquet \
  --version 'OFF-626c9d8' \
  --source-url 'https://huggingface.co/datasets/openfoodfacts/product-database/resolve/626c9d8/food.parquet' \
  --sha256 VERIFIED_SHA256
```

Use one verified complete OFF dump, not the public four-row regression fixture, for deployment. Parquet is read in batches and JSONL/Gzip line by line. A complete read validates the format/decompression; the full input hash is stored. Required disk space includes SQLite indexes, original row provenance and the SQLite transaction/WAL, and can greatly exceed compressed source size. Do not import into an existing fitness database. Imports acquire a catalogue writer lock but leave the diary separate.

```sh
.venv/bin/python -m server.nutrition import-ion \
  --catalog /PRIVATE_DATA/catalog.sqlite3 --archive /RAW/ion_db_20261201.json \
  --version FIC-public-2026-12-01 \
  --source-url 'https://ion.ru/nauka/baza-dannykh-khimicheskogo-sostava/1-1-baza-dannykh/1.1_baza%20dannih.html' \
  --sha256 25cfd862aacb2e796ce1ceecf24f7237880db7bf838092ed7904ec200ab40362
.venv/bin/python -m server.nutrition catalog-status --catalog /PRIVATE_DATA/catalog.sqlite3
```

### Source semantics and quality

Unknown/null is different from an explicit zero. Raw source strings and fields are retained. Negative/nonfinite amounts do not become a zero measurement. Nutrient forms and units remain distinct: no IU→ug, retinol→RAE, folate→DFE or volume→mass conversion is invented. Atwater energy expressions are retained in raw observations but only one available preferred kcal expression is returned. Total carbohydrate and available carbohydrate are not summed/interchanged.

USDA acquisition/sample rows are laboratory provenance, not consumer foods; they remain stored but are hidden from search and food detail endpoints. Orphan portions are retained in `source_quarantine`, not assigned to a guessed product.

Open Food Facts `_100g` mass values are normalized **grams**, including vitamins/minerals. `_unit` belongs to the original contributor `_value`; using it for `_100g` would produce factor-1000 or factor-1000000 errors. Energy stays in its stated normalized kJ/kcal fields, alcohol in volume percent, and pH separately. Liquid values can refer to 100 ml. If the mass/volume basis cannot be determined, API amounts are null while raw values are retained. Impossible per-100g macro/energy rows are quarantined. Net carbohydrates use `available_carbohydrate_g`. Different vitamin-A forms are not called RAE without evidence. [Official OFF product schema](https://openfoodfacts.github.io/documentation/docs/Product-Opener/schemas/schemas/product/).

The FIC public table's 2026-12-01 extraction contains shifted columns and duplicate source IDs. Those rows are quarantined in full; a broad macro/energy plausibility check catches additional obvious defects. Only kcal, protein, fat and carbohydrate units were confirmed by its UI. `ion_carbohydrate` retains its unspecified carbohydrate definition. Other original fields are stored but have null amounts and `unknown` units in the API until units are documented. Redistribution rights are unspecified: keep this private reference source outside Git and public distribution. Do not label it as a verified transcription of a particular Skurikhin/Tutelyan book.

`GET /v1/catalog/status` includes `status`, `sourceUrl` and `issues` per source, in addition to the common API fields. Counts refer to searchable foods; `internalAcquisitionRowsHidden`, quarantined row counts and unknown/invalid values are explicit quality limitations.

## Private Yandex Disk configuration

Example **structure only**, with placeholders rather than credentials, mode 0600:

```json
{"owners":{"FIREBASE_UID":{"tokenEnv":"NUTRITION_YANDEX_OWNER1"}}}
```

Set `NUTRITION_YANDEX_OWNER1` in the private service environment using the user's authorized Yandex OAuth provisioning process. Tokens are never supplied in an API request or sent to the phone. Each Firebase owner gets its own configured account. Do not reuse an unrelated account silently. The service creates only `disk:/Fitness App/Питание/YYYY/MM/DD/UUID_hash.ext`; client/model-supplied paths and remote URLs are not accepted.

It calls the official HTTPS Yandex API and validates returned signed upload/download hosts against Yandex-owned domains; redirects are not followed, and OAuth is never forwarded to a signed content URL. Existing-file conflicts or checksum mismatch return an error. A 201 upload response alone is insufficient: remote file size/hash must match. If Yandex metadata omits SHA-256, the service streams the remote file to hash it, bounded by the original size. No automatic phone-original deletion is implemented. [Yandex Disk REST API](https://yandex.com/dev/disk/rest/), [official provider upload example](https://contest.yandex.ru/tracks/python/data-processing-libraries/requests).

## PC mirror, edits and export

Create a private token file containing a current Firebase **ID token** (plain text or JSON `{ "idToken": "..." }`), obtained using the existing signed-in Firebase client flow. Do not paste it into a command, chat or repository. On Unix it must be mode 0600. A service-account credential is not accepted here. The PC CLI verifies HTTPS normally, then asks the protected server to verify the token before binding a local mirror to that server/owner. Use a separate mirror for each account/server. A private CA can be passed with `--ca-file`; TLS verification cannot be disabled.

```sh
python tools/nutrition_cli.py sync-pc \
  --url https://AUTHORIZED_PRIVATE_ENDPOINT \
  --token-file /PRIVATE/id-token.txt --mirror /PRIVATE/nutrition-mirror.sqlite3 \
  --device-id pc-main
python tools/nutrition_cli.py export-pc \
  --mirror /PRIVATE/nutrition-mirror.sqlite3 --output /PRIVATE/nutrition-export.json
python tools/nutrition_cli.py export-pc \
  --mirror /PRIVATE/nutrition-mirror.sqlite3 --output /PRIVATE/nutrition-nutrients.csv --format csv
```

For reviewed PC edits, supply `--mutations /PRIVATE/immutable-mutations.json --receipts /PRIVATE/new-receipts.json` to `sync-pc`. The file is an array of API mutations, including stable UUIDs and known base revisions. Retries must keep the exact content/ID. The client never removes the mutation file. Conflicts are saved as explicit receipts; correct the local edit against the returned revision with a **new mutation ID** only after reviewing both versions. CSV exports include confirmed meals only, one row per stored nutrient, with consumed amount calculated from the stored quantity/basis; unknown remains an empty numeric cell. JSON includes drafts, recipes, profiles, day completeness and tombstones for lossless review. Export files use new names and are never silently overwritten.

## Backup, restore and verification

```sh
.venv/bin/python -m server.nutrition backup \
  --diary /PRIVATE_DATA/diary.sqlite3 --destination /PRIVATE_BACKUP/diary-YYYYMMDD.sqlite3
```

This uses SQLite's online backup API and verifies `quick_check`, so committed WAL data are included. Do not copy only the `.sqlite3` file while its service is running. Keep versioned encrypted/off-machine backups under the user's existing backup policy. Restore into a **new private directory**, run `PRAGMA quick_check` and `PRAGMA foreign_key_check`, compare owner record/revision counts, and point only the dedicated nutrition service at the restored copy after review. Retain the previous copy. Catalogue data can be rebuilt from the verified immutable source files; preserve the source ledger/hashes and private ION raw/audit records. IDs use content hash, so rebuilding in a different import order does not remap foods.

`python tools/test_nutrition_backend.py` exercises real public source values and actual source defects, owner isolation, ID-token project/revocation checks, optimistic conflict/retry/delete semantics, cursor pagination, transactional rollback, online backup restoration, label numeric/unit/basis evidence, bounded images/hints, busy/cache behavior, provider host validation, verified archive responses and sanitized error bodies. Public fixture provenance/licences: `tools/nutrition_fixtures/PROVENANCE.md`.

Passing these tests does not establish real-photo recognition quality, actual GPU latency, live Firebase authorization, a working private HTTPS route, phone notification delivery or a real Yandex account archive. Record those separately during deployment/device acceptance. Use only real user-authorized photos for the independent Gemma/ChatGPT comparison; it is not performed by these synthetic protocol boundary tests.
