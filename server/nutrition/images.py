"""Transient input validation; this module never writes image bytes to disk."""
from __future__ import annotations

import base64
import binascii
import hashlib
import io
import warnings

from PIL import Image, UnidentifiedImageError
from .errors import ServiceError

MIME_FORMAT = {"image/jpeg": "JPEG", "image/png": "PNG", "image/webp": "WEBP"}
EXTENSIONS = {"image/jpeg": "jpg", "image/png": "png", "image/webp": "webp"}
MAX_PIXELS = 30_000_000


def decode_image(data: str, mime_type: str, limit: int, pixel_limit: int = MAX_PIXELS):
    if len(data) > ((limit + 2) // 3) * 4 + 4:
        raise ServiceError(413, "image_too_large", "The image exceeds the permitted size.")
    try:
        raw = base64.b64decode(data, validate=True)
    except (ValueError, binascii.Error) as exc:
        raise ServiceError(422, "invalid_image", "Image data must be valid base64.") from exc
    if not raw or len(raw) > limit:
        raise ServiceError(413, "image_too_large", "The image exceeds the permitted size.")
    try:
        with warnings.catch_warnings():
            # Enforce our explicit pixel ceiling below; Pillow's warning threshold varies by release.
            warnings.simplefilter("ignore", Image.DecompressionBombWarning)
            with Image.open(io.BytesIO(raw)) as image:
                if image.format != MIME_FORMAT.get(mime_type):
                    raise ServiceError(422, "image_type_mismatch", "The image format does not match its MIME type.")
                if image.width * image.height > pixel_limit or min(image.size) < 1:
                    raise ServiceError(413, "image_dimensions_too_large", "The image exceeds the permitted dimensions.")
                if getattr(image, "n_frames", 1) != 1:
                    raise ServiceError(422, "animated_image", "Use a single still image.")
                image.verify()
    except ServiceError:
        raise
    except (UnidentifiedImageError, OSError, ValueError, Image.DecompressionBombError, Image.DecompressionBombWarning) as exc:
        raise ServiceError(422, "invalid_image", "The image is damaged or unsupported.") from exc
    return raw, hashlib.sha256(raw).hexdigest()
