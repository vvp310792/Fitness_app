"""Private HTTP API. Start through `python -m server.nutrition serve`."""
from __future__ import annotations

import json
import sqlite3
from typing import Annotated

from fastapi import Depends, FastAPI, Header, Query
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from starlette.exceptions import HTTPException

from . import __version__
from .archive import Archiver
from .auth import FirebaseAuthenticator
from .catalog import Catalog
from .config import Settings
from .diary import Diary, IdentityReuse, InvalidCursor
from .errors import ServiceError
from .recognition import OllamaExtractor, Recognizer
from .schema import ArchiveRequest, RecognitionRequest, SyncRequest


def error_response(status, code, message, retry_after=None):
    headers = {"Retry-After": str(retry_after)} if retry_after else None
    return JSONResponse({"error": {"code": code, "message": message}}, status_code=status, headers=headers)


class BodyLimit:
    """Enforce a real streaming-body limit, including chunked requests."""
    def __init__(self, app, maximum=30 * 1024 * 1024):
        self.app, self.maximum = app, maximum

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http" or scope["method"] not in ("POST", "PUT", "PATCH"):
            return await self.app(scope, receive, send)
        maximum = self.maximum
        if scope.get("path") == "/v1/sync":
            maximum = 8 * 1024 * 1024
        if scope.get("path") == "/v1/recognize":
            maximum = 18 * 1024 * 1024
        chunks, total = [], 0
        headers = dict(scope.get("headers", []))
        if b"content-encoding" in headers and headers[b"content-encoding"].lower() != b"identity":
            return await error_response(415, "unsupported_encoding", "Compressed request bodies are not supported.")(scope, receive, send)
        try:
            declared = int(headers.get(b"content-length", b"0"))
        except ValueError:
            return await error_response(400, "invalid_content_length", "Invalid request length.")(scope, receive, send)
        if declared > maximum:
            return await error_response(413, "request_too_large", "The request exceeds the permitted size.")(scope, receive, send)
        while True:
            message = await receive()
            if message["type"] == "http.disconnect":
                return
            chunk = message.get("body", b"")
            total += len(chunk)
            if total > maximum:
                return await error_response(413, "request_too_large", "The request exceeds the permitted size.")(scope, receive, send)
            chunks.append(chunk)
            if not message.get("more_body", False):
                break
        body = b"".join(chunks)
        delivered = False

        async def replay():
            nonlocal delivered
            if not delivered:
                delivered = True
                return {"type": "http.request", "body": body, "more_body": False}
            return await receive()
        await self.app(scope, replay, send)


def create_app(settings: Settings | None = None, *, authenticator=None, extractor=None, archiver=None):
    """Explicit constructor injection supports isolated tests, never an HTTP/no-auth switch."""
    settings = settings or Settings.from_env()
    settings.prepare()
    catalog = Catalog(settings.data_dir / "catalog.sqlite3")
    diary = Diary(settings.data_dir / "diary.sqlite3")
    auth = authenticator or FirebaseAuthenticator(settings.firebase_project, settings.allowed_uids)
    recognizer = Recognizer(catalog, diary, extractor or OllamaExtractor(settings.ollama_url, settings.ollama_model, settings.model_timeout),
                            settings.data_dir / "recognition.lock", settings.ollama_model)
    archive = archiver or Archiver(settings, diary)
    app = FastAPI(title="Fitness Nutrition", version=__version__, docs_url=None, redoc_url=None, openapi_url=None)
    app.add_middleware(BodyLimit)
    app.state.catalog, app.state.diary = catalog, diary
    app.state.recognizer, app.state.settings = recognizer, settings

    @app.exception_handler(ServiceError)
    async def service_error(_request, exc):
        return error_response(exc.status, exc.code, exc.message, exc.retry_after)

    @app.exception_handler(RequestValidationError)
    async def invalid_request(_request, _exc):
        # Pydantic error details can echo base64, meal text or credentials. Do not expose them.
        return error_response(422, "validation_error", "Request fields, nutrient units or quantities are invalid.")

    @app.exception_handler(IdentityReuse)
    async def reused_identity(_request, _exc):
        return error_response(409, "request_identity_reused", "This request ID already belongs to different content; preserve the original request or use a new ID.")

    @app.exception_handler(InvalidCursor)
    async def invalid_cursor(_request, _exc):
        return error_response(409, "invalid_sync_cursor", "The sync cursor belongs to another history. Keep local edits and pull from cursor zero.")

    @app.exception_handler(sqlite3.OperationalError)
    async def database_busy(_request, _exc):
        return error_response(503, "database_unavailable", "The nutrition database is temporarily unavailable.", 30)

    @app.exception_handler(ValueError)
    async def invalid_value(_request, _exc):
        return error_response(422, "invalid_value", "Request values exceed the permitted limits or cannot be represented safely.")

    @app.exception_handler(HTTPException)
    async def http_error(_request, exc):
        return error_response(exc.status_code, "not_found" if exc.status_code == 404 else "http_error",
                              "The requested resource is unavailable.")

    def owner(authorization: Annotated[str | None, Header()] = None):
        return auth(authorization)

    @app.get("/healthz")
    def health():
        return {"service": "fitness-nutrition", "version": __version__, "status": "ok"}

    @app.get("/v1/catalog/status")
    def catalog_status(uid: str = Depends(owner)):
        try:
            archive_configured = bool(settings.archive_token(uid))
        except ValueError:
            archive_configured = False
        return {**catalog.status(), "schemaVersion": 1, "recognitionModel": settings.ollama_model,
                "archiveConfigured": archive_configured}

    @app.get("/v1/foods")
    def foods(q: str = Query(default="", max_length=300), limit: int = Query(default=20, ge=1, le=50),
              _uid: str = Depends(owner)):
        return catalog.search(q, limit)

    @app.get("/v1/foods/{food_id}")
    def food(food_id: str, _uid: str = Depends(owner)):
        if len(food_id) > 300:
            raise ServiceError(404, "food_not_found", "This catalogue food is unavailable.")
        result = catalog.food(food_id)
        if result is None:
            raise ServiceError(404, "food_not_found", "This catalogue food is unavailable.")
        return result

    @app.post("/v1/sync")
    def sync(request: SyncRequest, uid: str = Depends(owner)):
        return diary.sync(uid, request.deviceId, request.cursor, [m.model_dump() for m in request.mutations])

    @app.post("/v1/recognize")
    def recognize(request: RecognitionRequest, uid: str = Depends(owner)):
        return recognizer.recognize(uid, request)

    @app.post("/v1/photos/archive")
    def archive_photo(request: ArchiveRequest, uid: str = Depends(owner)):
        return archive.archive(uid, request)

    return app
