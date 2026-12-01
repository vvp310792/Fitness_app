"""Import, inspect, serve, back up and export the isolated nutrition databases."""
from __future__ import annotations

import argparse
import ipaddress
import json
import os
import sys
from pathlib import Path

from .catalog import Catalog, canonical_json
from .diary import Diary
from .importers import import_ion, import_off, import_usda


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    for name in ("import-usda", "import-off", "import-ion"):
        p = sub.add_parser(name)
        p.add_argument("--catalog", type=Path, required=True)
        p.add_argument("--archive", type=Path, required=True)
        p.add_argument("--version", required=True)
        p.add_argument("--source-url", required=True)
        p.add_argument("--sha256", required=True)
        p.add_argument("--priority", type=int, default=0)
    p = sub.add_parser("catalog-status")
    p.add_argument("--catalog", type=Path, required=True)
    p = sub.add_parser("search")
    p.add_argument("--catalog", type=Path, required=True)
    p.add_argument("query")
    p = sub.add_parser("serve")
    p.add_argument("--host", default="127.0.0.1")
    p.add_argument("--port", type=int, default=8174)
    p.add_argument("--ssl-certfile", type=Path)
    p.add_argument("--ssl-keyfile", type=Path)
    p = sub.add_parser("backup")
    p.add_argument("--diary", type=Path, required=True)
    p.add_argument("--destination", type=Path, required=True)
    p = sub.add_parser("export-local")
    p.add_argument("--diary", type=Path, required=True)
    p.add_argument("--owner", required=True)
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--format", choices=("json", "csv"), default="json")
    p = sub.add_parser("sync-pc")
    p.add_argument("--url", required=True)
    p.add_argument("--token-file", type=Path, required=True)
    p.add_argument("--mirror", type=Path, required=True)
    p.add_argument("--device-id", required=True)
    p.add_argument("--mutations", type=Path)
    p.add_argument("--receipts", type=Path)
    p.add_argument("--ca-file", type=Path)
    p = sub.add_parser("export-pc")
    p.add_argument("--mirror", type=Path, required=True)
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--format", choices=("json", "csv"), default="json")
    args = parser.parse_args(argv)
    if os.name != "nt":
        os.umask(0o077)
    if args.command.startswith("import-"):
        result = {"import-usda": import_usda, "import-off": import_off, "import-ion": import_ion}[args.command](
            Catalog(args.catalog), args.archive, args.version, args.source_url, args.sha256, args.priority)
        print(canonical_json(result))
    elif args.command == "catalog-status":
        print(json.dumps(Catalog(args.catalog).status(), ensure_ascii=False, indent=2))
    elif args.command == "search":
        print(json.dumps(Catalog(args.catalog).search(args.query), ensure_ascii=False, indent=2))
    elif args.command == "serve":
        import uvicorn
        from .app import create_app
        address = ipaddress.ip_address(args.host)
        has_tls = bool(args.ssl_certfile and args.ssl_keyfile)
        if bool(args.ssl_certfile) != bool(args.ssl_keyfile):
            parser.error("TLS requires both certificate and key")
        if address.is_unspecified or address.is_multicast or not (address.is_loopback or address.is_private):
            parser.error("bind to an explicit private/loopback IP, never a wildcard or public interface")
        if not address.is_loopback and not has_tls:
            parser.error("non-loopback private binding requires TLS; use loopback behind the existing HTTPS tunnel")
        uvicorn.run(create_app(), host=args.host, port=args.port, workers=1, access_log=False,
                    proxy_headers=False, limit_concurrency=16, timeout_keep_alive=5,
                    ssl_certfile=str(args.ssl_certfile) if has_tls else None,
                    ssl_keyfile=str(args.ssl_keyfile) if has_tls else None)
    elif args.command == "backup":
        if not args.diary.is_file():
            parser.error("source diary does not exist")
        Diary(args.diary).backup(args.destination)
        print(canonical_json({"status": "verified", "destination": str(args.destination)}))
    elif args.command in ("export-local", "export-pc"):
        from .client import Mirror, export_csv, write_private
        if args.command == "export-local":
            if not args.diary.is_file():
                parser.error("source diary does not exist")
            records = Diary(args.diary).export(args.owner)
        else:
            if not args.mirror.is_file():
                parser.error("source mirror does not exist")
            mirror = Mirror(args.mirror)
            try:
                records = mirror.export()
            finally:
                mirror.close()
        write_private(args.output, export_csv(records) if args.format == "csv" else json.dumps(records, ensure_ascii=False, indent=2))
        print(canonical_json({"status": "exported", "recordCount": len(records), "output": str(args.output)}))
    elif args.command == "sync-pc":
        from .client import sync_pc, write_private
        from .schema import Mutation, SyncRequest
        mutations = json.loads(args.mutations.read_text(encoding="utf-8")) if args.mutations else []
        if not isinstance(mutations, list):
            parser.error("mutation file must contain an array of immutable API mutations")
        try:
            request = SyncRequest(deviceId=args.device_id)
            parsed_mutations = [Mutation.model_validate(m) for m in mutations]
        except ValueError:
            parser.error("mutation file has invalid fields, units or quantities")
        if parsed_mutations and not args.receipts:
            parser.error("--receipts is required when submitting edits, so conflicts remain reviewable")
        if args.receipts and args.receipts.exists():
            parser.error("receipt destination already exists; select a new filename")
        result = sync_pc(args.url, args.token_file, args.mirror, args.device_id,
                         [m.model_dump() for m in parsed_mutations], args.ca_file)
        if args.receipts:
            write_private(args.receipts, json.dumps(result, ensure_ascii=False, indent=2))
        print(canonical_json({k: v if k not in ("applied", "conflicts") else len(v) for k, v in result.items()}))
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (ValueError, OSError) as exc:
        # Operator errors do not print HTTP exceptions/URLs/tokens. Values raised by
        # these helpers are controlled messages; auth secrets are never in messages.
        print("Nutrition command failed: " + str(exc), file=sys.stderr)
        sys.exit(2)
