#!/usr/bin/env python3
"""Portable entry point; see server/nutrition/README.md."""
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from server.nutrition.__main__ import main

if __name__ == "__main__":
    raise SystemExit(main())
