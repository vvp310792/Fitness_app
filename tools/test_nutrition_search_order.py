"""Ordered FTS cursor regressions, including the page-boundary tie group.

Public composition fixtures retain their documented values and provenance.
Synthetic rows below contain search metadata only, no nutrient measurements or
personal diary data. The exhaustive SQL is the previous implementation's full
sort, used as an independent differential oracle for the new streaming search.
"""
from __future__ import annotations

import contextlib
import sqlite3
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from server.nutrition.catalog import Catalog, file_sha256
from server.nutrition.importers import import_off, import_usda

FIXTURES = Path(__file__).with_name("nutrition_fixtures")

EXHAUSTIVE_SQL = """SELECT f.*,s.source,s.version,s.source_url,s.license
 FROM foods_fts x JOIN foods f ON f.rowid=x.rowid
 JOIN source_editions s ON s.edition=f.edition
 WHERE foods_fts MATCH ? AND s.status='ready' AND f.name<>''
 AND f.data_type NOT IN ('sample_food','market_acquisition','sub_sample_food','agricultural_acquisition')
 AND NOT EXISTS (SELECT 1 FROM foods n JOIN source_editions ns ON ns.edition=n.edition
   WHERE n.native_id=f.native_id AND ns.source=s.source AND ns.status='ready'
   AND n.name<>'' AND n.data_type NOT IN ('sample_food','market_acquisition','sub_sample_food','agricultural_acquisition')
   AND (ns.priority>s.priority OR (ns.priority=s.priority AND ns.edition>s.edition)))
 ORDER BY bm25(foods_fts),
 CASE f.data_type WHEN 'foundation_food' THEN 0 WHEN 'sr_legacy_food' THEN 1 ELSE 2 END,
 s.priority DESC,f.id LIMIT ?"""


class SearchOrderingTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.catalog = Catalog(Path(self.tmp.name) / "catalog.db")
        for name, version, priority in (
            ("usda_sr_public_subset.zip", "SR-real-fixture", 0),
            ("usda_foundation_public_subset.zip", "Foundation-real-fixture", 100),
        ):
            path = FIXTURES / name
            import_usda(self.catalog, path, version, "https://fdc.nal.usda.gov/", file_sha256(path), priority)
        path = FIXTURES / "off_public_rows.jsonl"
        import_off(self.catalog, path, "OFF-real-fixture", "https://world.openfoodfacts.org/", file_sha256(path))

    def exhaustive(self, query, limit):
        # Tests supply plain words/digits; injection/tokenization has its own gate.
        phrase = " AND ".join('"' + word + '"*' for word in query.split())
        with self.catalog.connect() as db:
            rows = db.execute(EXHAUSTIVE_SQL, (phrase, limit + 1)).fetchall()
            return {"foods": [self.catalog._food(db, row) for row in rows[:limit]],
                    "hasMore": len(rows) > limit}

    @staticmethod
    def edition(db, version, priority=0):
        return db.execute("""INSERT INTO source_editions
            (source,version,source_url,license,sha256,priority,status)
            VALUES('search-test',?,'https://example.invalid/search-test',
            'Synthetic search metadata; no composition data',?,?, 'ready')""",
            (version, "synthetic-" + version, priority)).lastrowid

    @staticmethod
    def metadata(db, edition, identifier, name, data_type="branded_food", native_id=None, search_text=None, brand=""):
        text = name if search_text is None else search_text
        rowid = db.execute("""INSERT INTO foods
            (id,edition,native_id,name,data_type,brand,barcode,basis_quantity,basis_unit,search_text,raw_json)
            VALUES(?,?,?,?,?,?,'',100,'g',?,?)""",
            (identifier, edition, native_id or identifier, name, data_type, brand, text,
             '{"purpose":"synthetic search ordering metadata only"}')).lastrowid
        # Deliberately index invalid/internal rows too, so availability filters
        # are exercised independently of the importer's indexing filter.
        db.execute("INSERT INTO foods_fts(rowid,name,brand,search_text) VALUES(?,?,?,?)",
                   (rowid, name, brand, text))

    def test_public_source_results_match_previous_full_sort_and_keep_snapshots(self):
        for query in ("raw", "butter", "spinach", "chicken", "green", "0000105000219", "absentwordxyz"):
            for limit in (1, 2, 50):
                with self.subTest(query=query, limit=limit):
                    self.assertEqual(self.catalog.search(query, limit), self.exhaustive(query, limit))

    def test_entire_boundary_rank_group_keeps_type_priority_id_and_valid_editions(self):
        with self.catalog.connect() as db:
            ordinary = self.edition(db, "ordinary")
            priority = self.edition(db, "priority", 100)
            unavailable = self.edition(db, "unavailable-newer", 500)
            # More ties than any API page. The winners are inserted LAST,
            # which catches LIMIT-before-tie-break implementations.
            for index in range(80):
                self.metadata(db, ordinary, "test:branded:" + str(index), "boundary fixture")
            self.metadata(db, ordinary, "test:sr", "boundary fixture", "sr_legacy_food")
            self.metadata(db, ordinary, "test:foundation:ordinary", "boundary fixture", "foundation_food")
            self.metadata(db, priority, "test:foundation:z", "boundary fixture", "foundation_food")
            self.metadata(db, priority, "test:foundation:a", "boundary fixture", "foundation_food", native_id="same-native")
            self.metadata(db, unavailable, "test:missing-name", "", native_id="same-native", search_text="boundary fixture")
            self.metadata(db, unavailable, "test:lab", "boundary fixture", "sample_food")
            self.metadata(db, unavailable, "test:new-valid", "boundary fixture", native_id="test:branded:0")
        found = self.catalog.search("boundary", 2)
        self.assertEqual([food["id"] for food in found["foods"]], ["test:foundation:a", "test:foundation:z"])
        self.assertTrue(found["hasMore"])
        for limit in (1, 2, 50):
            self.assertEqual(self.catalog.search("boundary", limit), self.exhaustive("boundary", limit))

    def test_early_cursor_stop_reads_boundary_ties_and_one_lower_rank_only(self):
        with self.catalog.connect() as db:
            edition = self.edition(db, "cursor-stop")
            self.metadata(db, edition, "test:needle:z", "needle")
            self.metadata(db, edition, "test:needle:a", "needle")
            for index in range(200):
                self.metadata(db, edition, "test:weak:" + str(index),
                              "needle in a deliberately longer synthetic search record with extra words " + str(index))
        count = {"yielded": 0, "closed": False}
        original_connect = self.catalog.connect

        class Cursor:
            def __init__(self, cursor):
                self.cursor = cursor
            def __iter__(self):
                return self
            def __next__(self):
                row = next(self.cursor)
                count["yielded"] += 1
                return row
            def close(self):
                count["closed"] = True
                self.cursor.close()

        class Connection:
            def __init__(self, db):
                self.db = db
            def execute(self, sql, *args):
                cursor = self.db.execute(sql, *args)
                return Cursor(cursor) if "FROM foods_fts x" in sql else cursor

        @contextlib.contextmanager
        def watched_connect():
            with original_connect() as db:
                yield Connection(db)

        with mock.patch.object(self.catalog, "connect", watched_connect):
            found = self.catalog.search("needle", 1)
        self.assertEqual(found["foods"][0]["id"], "test:needle:a")
        self.assertTrue(found["hasMore"])
        self.assertEqual(count["yielded"], 3)  # Two tied winners + the first weaker row.
        self.assertTrue(count["closed"])
        self.assertEqual(found, self.exhaustive("needle", 1))

    def test_search_never_reads_food_provenance_blobs(self):
        expected = self.exhaustive("raw", 2)
        original_connect = self.catalog.connect

        @contextlib.contextmanager
        def guarded_connect():
            with original_connect() as db:
                db.set_authorizer(lambda action, table, column, _database, _context:
                    sqlite3.SQLITE_DENY if action == sqlite3.SQLITE_READ and table == "foods"
                    and column == "raw_json" else sqlite3.SQLITE_OK)
                yield db

        with mock.patch.object(self.catalog, "connect", guarded_connect):
            self.assertEqual(self.catalog.search("raw", 2), expected)

    def test_explicit_bm25_does_not_inherit_another_rank_mapping(self):
        with self.catalog.connect() as db:
            edition = self.edition(db, "rank-mapping")
            self.metadata(db, edition, "test:weighted:a", "needle", brand="unrelated")
            self.metadata(db, edition, "test:weighted:z", "needle with more descriptive words", brand="needle needle")
            db.execute("INSERT INTO foods_fts(foods_fts,rank) VALUES('rank','bm25(0,100,0)')")
        self.assertEqual(self.catalog.search("needle", 1), self.exhaustive("needle", 1))


if __name__ == "__main__":
    unittest.main()
