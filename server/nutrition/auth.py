"""Only Firebase ID tokens for the configured project and allowed owner are accepted."""
from __future__ import annotations

import threading
import os
import json
from .errors import ServiceError


class FirebaseAuthenticator:
    def __init__(self, project: str, allowed_uids: frozenset[str]):
        self.project = project
        self.allowed_uids = allowed_uids
        self._app = None
        self._lock = threading.Lock()

    def __call__(self, authorization: str | None):
        if not authorization or not authorization.startswith("Bearer "):
            raise ServiceError(401, "authentication_required", "A Firebase ID token is required.")
        token = authorization[7:].strip()
        if not token or len(token) > 16000 or any(c.isspace() for c in token):
            raise ServiceError(401, "invalid_token", "The ID token is invalid or expired.")
        try:
            import firebase_admin
            from firebase_admin import auth
            with self._lock:
                if self._app is None:
                    # ADC/service-account credentials must exist outside the repository.
                    # No unverified JWT decode or client-selected owner fallback exists.
                    raw = os.environ.get("FITNESS_FIREBASE_JSON")
                    if raw:
                        from firebase_admin import credentials
                        config = json.loads(raw)
                        if config.get("project_id") != self.project:
                            raise ValueError("credential project mismatch")
                        credential = credentials.Certificate(config)
                        self._app = firebase_admin.initialize_app(credential, options={"projectId": self.project},
                                                                  name="nutrition-" + str(id(self)))
                    else:
                        self._app = firebase_admin.initialize_app(options={"projectId": self.project},
                                                                  name="nutrition-" + str(id(self)))
            claims = auth.verify_id_token(token, app=self._app, check_revoked=True, clock_skew_seconds=30)
        except ImportError as exc:
            raise ServiceError(503, "authentication_unavailable", "Install the nutrition server dependencies.", 60) from exc
        except Exception as exc:
            # Firebase exceptions are not returned or logged: they can contain tokens.
            kind = type(exc).__name__
            if kind in {"ExpiredIdTokenError", "RevokedIdTokenError", "InvalidIdTokenError", "UserDisabledError", "UserNotFoundError", "InvalidArgumentError"}:
                raise ServiceError(401, "invalid_token", "The ID token is invalid, expired or disabled.") from exc
            raise ServiceError(503, "authentication_unavailable", "Firebase verification is temporarily unavailable; check server credentials.", 60) from exc
        uid = claims.get("uid") or claims.get("sub")
        if not isinstance(uid, str) or not uid or claims.get("sub") != uid or claims.get("aud") != self.project or claims.get("iss") != "https://securetoken.google.com/" + self.project:
            raise ServiceError(401, "invalid_token", "The ID token does not belong to this application.")
        if uid not in self.allowed_uids:
            raise ServiceError(403, "owner_not_allowed", "This account is not authorized for the nutrition server.")
        return uid
