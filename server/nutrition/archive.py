"""Idempotent private Yandex Disk archive with remote SHA-256 verification."""
from __future__ import annotations

import hashlib
from urllib.parse import urlsplit
from uuid import UUID

import httpx

from .errors import ServiceError
from .images import EXTENSIONS, decode_image

API = "https://cloud-api.yandex.net/v1/disk"


def allowed_yandex_url(url):
    try:
        value = urlsplit(url)
        host = value.hostname or ""
        return (value.scheme == "https" and not value.username and not value.password
                and value.port in (None, 443) and not value.fragment
                and any(host == suffix or host.endswith("." + suffix)
                        for suffix in ("yandex.net", "yandex.ru", "yandex.com")))
    except (TypeError, ValueError):
        return False


class YandexDisk:
    def __init__(self, token: str):
        self.token = token

    def archive(self, path, raw, mime_type, expected_hash):
        try:
            with httpx.Client(timeout=httpx.Timeout(90, connect=10), follow_redirects=False, trust_env=False) as client:
                metadata = self._metadata(client, path)
                if metadata is not None:
                    self._verify(client, path, metadata, len(raw), expected_hash)
                    return
                directory = "disk:"
                for name in path[len("disk:/"):].split("/")[:-1]:
                    directory += "/" + name
                    self._api(client, "PUT", "/resources", {"path": directory}, acceptable={201, 409})
                response = self._api(client, "GET", "/resources/upload", {"path": path, "overwrite": "false"}, acceptable={200, 409})
                if response.status_code == 200:
                    link = self._json(response).get("href")
                    if not allowed_yandex_url(link):
                        raise ServiceError(503, "archive_invalid_provider_link", "Yandex returned an unsupported upload destination.", 60)
                    # The signed upload URL gets no OAuth header; redirects are never followed.
                    uploaded = client.put(link, content=raw, headers={"Content-Type": mime_type, "Sha256": expected_hash})
                    if uploaded.status_code not in (201, 202, 409):
                        self._upstream_error(uploaded.status_code)
                metadata = self._metadata(client, path)
                if metadata is None:
                    raise ServiceError(503, "archive_pending_verification", "The archive is not yet visible for verification; the original is preserved.", 30)
                self._verify(client, path, metadata, len(raw), expected_hash)
        except ServiceError:
            raise
        except (httpx.HTTPError, OSError, ValueError, TypeError, KeyError) as exc:
            raise ServiceError(503, "archive_unavailable", "Yandex Disk is temporarily unavailable; the original is preserved.", 60) from exc

    @staticmethod
    def _json(response):
        if len(response.content) > 256 * 1024:
            raise ServiceError(503, "archive_invalid_response", "The archive service returned an invalid response.", 60)
        value = response.json()
        if not isinstance(value, dict):
            raise ValueError("invalid provider response")
        return value

    @staticmethod
    def _upstream_error(status):
        if status in (401, 403):
            raise ServiceError(503, "archive_authorization_required", "The server's Yandex authorization needs to be renewed.", 300)
        if status == 507:
            raise ServiceError(503, "archive_storage_full", "Yandex Disk has insufficient free space; the original is preserved.", 300)
        raise ServiceError(503, "archive_unavailable", "Yandex Disk could not complete the archive; the original is preserved.", 60)

    def _api(self, client, method, endpoint, params, acceptable):
        response = client.request(method, API + endpoint, params=params,
                                  headers={"Authorization": "OAuth " + self.token})
        if response.status_code not in acceptable:
            self._upstream_error(response.status_code)
        return response

    def _metadata(self, client, path):
        response = self._api(client, "GET", "/resources", {"path": path, "fields": "type,size,sha256"}, {200, 404})
        return self._json(response) if response.status_code == 200 else None

    def _verify(self, client, path, metadata, expected_size, expected_hash):
        if metadata.get("type") != "file" or metadata.get("size") != expected_size:
            raise ServiceError(409, "archive_file_conflict", "The archive path contains a different file; the local original is preserved.")
        remote_hash = metadata.get("sha256")
        if isinstance(remote_hash, str) and remote_hash:
            if remote_hash.lower() != expected_hash:
                raise ServiceError(409, "archive_checksum_mismatch", "The remote checksum differs; the local original is preserved.")
            return
        # A provider that omits SHA-256 must prove the actual downloaded bytes.
        response = self._api(client, "GET", "/resources/download", {"path": path}, {200})
        link = self._json(response).get("href")
        if not allowed_yandex_url(link):
            raise ServiceError(503, "archive_invalid_provider_link", "Yandex returned an unsupported verification destination.", 60)
        digest, count = hashlib.sha256(), 0
        with client.stream("GET", link) as download:
            if download.status_code != 200:
                self._upstream_error(download.status_code)
            for chunk in download.iter_bytes():
                count += len(chunk)
                if count > expected_size:
                    raise ServiceError(409, "archive_checksum_mismatch", "The remote file differs; the local original is preserved.")
                digest.update(chunk)
        if count != expected_size or digest.hexdigest() != expected_hash:
            raise ServiceError(409, "archive_checksum_mismatch", "The remote checksum differs; the local original is preserved.")


class Archiver:
    def __init__(self, settings, diary, disk_factory=YandexDisk):
        self.settings, self.diary, self.disk_factory = settings, diary, disk_factory

    def archive(self, owner, request):
        try:
            token = self.settings.archive_token(owner)
        except ValueError as exc:
            raise ServiceError(503, "archive_not_configured", "The server administrator must correct the private per-owner Yandex archive configuration.", 300) from exc
        if not token:
            raise ServiceError(503, "archive_not_configured", "Configure this account's Yandex OAuth token on the server; the phone keeps the original.", 300)
        raw, digest = decode_image(request.data, request.mimeType, 20 * 1024 * 1024, pixel_limit=100_000_000)
        if digest != request.sha256:
            raise ServiceError(422, "photo_checksum_mismatch", "The photo does not match the declared SHA-256.")
        known_path = self.diary.archive(owner, request.photoId, digest)
        # UUID is parsed again before use in a provider path. No client path is used.
        photo_id = str(UUID(request.photoId))
        filename = photo_id + "_" + digest[:16] + "." + EXTENSIONS[request.mimeType]
        path = known_path or "disk:/Fitness App/Питание/" + request.date.replace("-", "/") + "/" + filename
        self.disk_factory(token).archive(path, raw, request.mimeType, digest)
        self.diary.save_archive(owner, request.photoId, digest, path)
        return {"photoId": request.photoId, "archivePath": path, "sha256": digest, "status": "archived"}
