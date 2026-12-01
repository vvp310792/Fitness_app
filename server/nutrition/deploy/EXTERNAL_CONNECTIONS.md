# Provision the remaining nutrition connections

These are inactive templates. They contain no credentials, do not create a DNS
record, and do not replace any existing tunnel or archive configuration. The
nutrition API continues to require an allowed owner's Firebase ID token.

## A dedicated HTTPS hostname

The runtime needs a dedicated Cloudflare Tunnel that routes exactly the chosen
nutrition hostname to `http://127.0.0.1:8174`. Use the existing domain in the
owner's Cloudflare account. Check that the exact proposed hostname is unused;
do not replace a record or add a route to another application's tunnel.

Two provisioning methods are supported. Prefer a dedicated tunnel token if the
owner can create the tunnel and route in the dashboard. That token grants the
connector access to this tunnel without giving the running service an account
management API token.

| Provisioning method | Material saved privately in BWS | Required access |
| --- | --- | --- |
| Owner creates the tunnel and route in the Cloudflare dashboard | New `NUTRITION_CLOUDFLARED_TOKEN`; separate non-secret tunnel ID and hostname | Token for the new nutrition tunnel only |
| Assistant creates the new tunnel and exact DNS record through the API | New `NUTRITION_CLOUDFLARE_ENV`, containing `CF_TOKEN`, `CF_ACCOUNT_ID`, `CF_ZONE_ID`, `CF_HOSTNAME` | Account → Cloudflare Tunnel → Edit, scoped to the intended account; Zone → DNS → Edit, scoped to the intended zone |

Cloudflare's API also names the tunnel permission `Cloudflare Tunnel Write`
(or its documented Cloudflare One connector equivalents). The zone/account IDs
must be supplied explicitly, so broad account or zone discovery permissions
are unnecessary. The API token is only for provisioning; the resulting
dedicated tunnel token is what the connector runs with.

On the observed machine, the previously inspected `ARCHIVE_CLOUDFLARE_ENV`
credential returned HTTP 401 `Invalid API Token`. `ARCHIVE_CLOUDFLARED_CERT_PEM`
did not establish a usable new-tunnel setup. Neither is a valid replacement for
new nutrition-specific provisioning. Preserve unrelated `ARCHIVE_*` and
`BIOINFO_CLOUDFLARED_TUNNEL_JSON` secrets and existing services.

After provisioning:

1. Read only the new BWS secret through the existing approved `bwsrun.py`
   workflow. Transfer the tunnel token over encrypted SSH stdin to
   `nutrition_private/cloudflare-nutrition.token`, mode 0600, in the existing
   mode 0700 directory. Never put the value in chat, a command argument, Git,
   the APK, logs, or a temporary PC file.
2. For API provisioning, apply `cloudflare-ingress.json.example` only to the
   new tunnel after replacing the hostname. Its last rule returns 404 for
   other hosts. Create only that hostname's proxied CNAME to
   `<NEW_TUNNEL_ID>.cfargotunnel.com`.
3. Copy the empty `cloudflared-nutrition.yml.example` to the private path in
   the unit. Copy `fitness-nutrition-tunnel.service.example` as the **new user
   unit** `fitness-nutrition-tunnel.service`. Do not use the generic
   `cloudflared service install` command, and do not edit another unit.
4. Start only this unit. Inspect its connection state without debug logging.
   The installed connector must support `--token-file` (Cloudflare documents
   support from version 2025.4.0). A named tunnel can use the documented
   process-only `TUNNEL_DNS_RESOLVER_ADDRS=IP:PORT` or
   `TUNNEL_TRANSPORT_PROTOCOL=http2` if the authorized network path requires
   them. These options are not a guarantee of connectivity.
5. Verify normal public TLS validation, HTTPS `/healthz` → 200, no-token
   `/v1/catalog/status` → 401, and a real allowed Firebase ID token → 200.
   Only then set the phone/PC nutrition URL and enable the dedicated unit.

Do not add an interactive email/Cloudflare Access login gate to this API: the
native clients use Firebase bearer tokens. Keep Ollama on loopback. Do not
enable debug logs, request-body logs, or Authorization-header logs.

The observed Quick Tunnel test failed before allocation because
`api.trycloudflare.com` could not resolve through the host resolver. One
process-only DNS override did not change that quick-registration behavior.
No temporary public URL exists. A working named tunnel still requires usable
process DNS and outbound Cloudflare connectivity (port 7844 over UDP or TCP).
No global DNS, firewall, route, or existing service change is included here.

Official documentation, checked 2026-12-01:

- [Cloudflare tunnel creation, permissions, routes and DNS](https://developers.cloudflare.com/tunnel/get-started/)
- [Token files, process DNS, transport and logging parameters](https://developers.cloudflare.com/tunnel/reference/run-parameters/)
- [Cloudflare connection diagnosis](https://developers.cloudflare.com/tunnel/troubleshooting/)

## The owner's Yandex Disk photo archive

The current archive path is `disk:/Fitness App/Питание/YYYY/MM/DD/…`. Yandex
documents `cloud_api:disk.read` for reading the user's Disk and
`cloud_api:disk.write` for writing anywhere on that Disk. Both are needed here:
the service uploads and verifies the remote size/hash, with a bounded download
verification if SHA-256 metadata is absent. `cloud_api:disk.info` is not a
substitute for these permissions and is not required by the archive routine.

These provider permissions are broader than a single directory; the service
itself restricts operations to its fixed archive prefix. The narrower
`cloud_api:disk.app_folder` permission applies to the provider's application
folder, addressed as `app:/`, and does **not** authorize the currently agreed
`disk:/Fitness App/Питание` path. Moving to that narrower permission would
require a separate archive-path change and verification.

The previously inspected `YANDEX_OAUTH_JSON` token returned HTTP 403
`ForbiddenError` both for a metadata read in the intended folder and for an
upload-URL request in that folder. No file was uploaded. Its future expiry
does not establish the required permissions. Do not reuse an unrelated
account's token or broaden another application's access silently.

Complete the provider authorization once in the intended owner's Yandex
account with the two required permissions. Save the newly authorized OAuth
JSON in a **new** BWS secret `NUTRITION_YANDEX_OAUTH_JSON` (at minimum the
`access_token` member). Use provider token refresh only if the existing OAuth
application already has the required consent; refreshing a token is not a
way to grant new scopes. Never paste any token into chat.

After authorization:

1. Read the new secret with the existing BWS workflow, keeping it in process
   memory, and provision only its access token into
   `NUTRITION_YANDEX_OWNER1` in private `server.env`, mode 0600, over SSH stdin.
   Update this file atomically while preserving existing Firebase settings.
2. Copy `archive-owners.json.example` to
   `nutrition_private/archive-owners.json`, mode 0600. Populate the existing
   allowed Firebase UID from the private server configuration, not from an
   arbitrary client input. Add
   `NUTRITION_ARCHIVE_CONFIG=/mnt/18T/claude_vvp/fitness_app/nutrition_private/archive-owners.json`
   to the private environment.
3. Verify authorization only within the intended archive prefix; an absent
   folder may legitimately return 404. Restart only `fitness-nutrition.service`
   to load the new private environment. Check `archiveConfigured` with the
   authenticated owner.
4. Archive a user-authorized original photo through the normal app flow.
   Confirm remote bytes/size/checksum and an idempotent repeat. Keep the phone
   original. An HTTP upload success alone is not a verified archive.

Official documentation, checked 2026-12-01:

- [Yandex Disk OAuth permissions and authorization](https://yandex.ru/dev/yandex-360/disk/rest/ru/concepts/quickstart)
- [Yandex application folders and `app:/`](https://yandex.ru/dev/yandex-360/disk/rest/ru/concepts/app-folders)

The deployed service intentionally returns actionable `archive_not_configured`
until its owner-specific token is configured. No secret is needed in Android,
the PC mirror, or the repository.
