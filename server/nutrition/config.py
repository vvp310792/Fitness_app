"""Fail-closed server configuration. Credentials stay in a private environment/file."""
from __future__ import annotations

import ipaddress
import json
import os
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import urlsplit


@dataclass(frozen=True)
class Settings:
    data_dir: Path
    allowed_uids: frozenset[str]
    firebase_project: str = "fitness-app-b0d75"
    ollama_url: str = "http://127.0.0.1:11434"
    ollama_model: str = "gemma4:26b"
    model_timeout: float = 90.0
    archive_config: Path | None = None

    @classmethod
    def from_env(cls):
        raw_dir = os.environ.get("NUTRITION_DATA_DIR")
        if not raw_dir:
            raise ValueError("NUTRITION_DATA_DIR is required; use a private directory outside Git")
        owners = frozenset(x.strip() for x in os.environ.get("NUTRITION_ALLOWED_UIDS", "").split(",") if x.strip())
        if not owners:
            raise ValueError("NUTRITION_ALLOWED_UIDS must explicitly authorize at least one Firebase UID")
        project = os.environ.get("NUTRITION_FIREBASE_PROJECT", "fitness-app-b0d75")
        if project != "fitness-app-b0d75":
            raise ValueError("unexpected Firebase project")
        url = os.environ.get("NUTRITION_OLLAMA_URL", "http://127.0.0.1:11434").rstrip("/")
        parsed = urlsplit(url)
        try:
            local = ipaddress.ip_address(parsed.hostname or "").is_loopback
        except ValueError:
            local = parsed.hostname == "localhost"
        if parsed.scheme not in ("http", "https") or not local or parsed.username or parsed.password or parsed.path or parsed.query or parsed.fragment:
            raise ValueError("Ollama must use a fixed loopback URL (use a dedicated tunnel if remote)")
        timeout = float(os.environ.get("NUTRITION_MODEL_TIMEOUT", "90"))
        if not 5 <= timeout <= 180:
            raise ValueError("model timeout must be between 5 and 180 seconds")
        model = os.environ.get("NUTRITION_OLLAMA_MODEL", "gemma4:26b")
        if not model or len(model) > 100 or any(c.isspace() for c in model):
            raise ValueError("invalid model name")
        archive = os.environ.get("NUTRITION_ARCHIVE_CONFIG")
        return cls(Path(raw_dir), owners, project, url, model, timeout, Path(archive) if archive else None)

    def prepare(self):
        self.data_dir.mkdir(parents=True, exist_ok=True, mode=0o700)
        if self.data_dir.stat().st_mode & 0o077:
            raise ValueError("nutrition data directory must be private (mode 0700)")
        if not self.allowed_uids:
            raise ValueError("at least one allowed owner is required")

    def archive_token(self, owner):
        if not self.archive_config:
            return None
        try:
            # Configuration is operator-controlled; no path is accepted from a request.
            if self.archive_config.stat().st_mode & 0o077:
                raise ValueError("archive config must be readable only by its owner (mode 0600)")
            config = json.loads(self.archive_config.read_text(encoding="utf-8"))
            entry = config.get("owners", {}).get(owner)
            if not entry:
                return None
            if set(entry) != {"tokenEnv"}:
                raise ValueError("archive owner config must contain only tokenEnv")
            name = entry["tokenEnv"]
            if not isinstance(name, str) or not name.startswith("NUTRITION_YANDEX_"):
                raise ValueError("invalid archive token environment reference")
            token = os.environ.get(name)
            return token.strip() if token and token.strip() else None
        except (OSError, json.JSONDecodeError, AttributeError, TypeError) as exc:
            raise ValueError("invalid archive configuration") from exc
