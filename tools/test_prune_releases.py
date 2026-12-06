import unittest

from prune_releases import plan, published


def release(n, draft=False, uploaded=True):
    return {"id": n, "tag_name": f"v1.0.{n}", "draft": draft,
            "published_at": None if draft else f"2026-12-06T00:{n:02d}:00Z",
            "assets": [{"name": "UDP-RDP.apk", "state": "uploaded" if uploaded else "new", "size": 1}]}


class RetentionTest(unittest.TestCase):
    def test_keep_newest_ten_across_unsorted_snapshot(self):
        releases = [release(n) for n in range(1, 24)]
        self.assertEqual([r["id"] for r in plan(releases, "v1.0.23", "v1.0.23")], list(range(13, 0, -1)))

    def test_draft_is_not_deleted_or_counted(self):
        releases = [release(n) for n in range(1, 11)] + [release(20, draft=True)]
        self.assertEqual(plan(releases, "v1.0.10", "v1.0.10"), [])
        self.assertEqual(len(published(releases)), 10)

    def test_old_rerun_is_safe(self):
        releases = [release(n) for n in range(1, 20)]
        self.assertEqual(plan(releases, "v1.0.3", "v1.0.19"), [])

    def test_incomplete_upload_is_rejected(self):
        with self.assertRaises(ValueError):
            plan([release(11, uploaded=False)], "v1.0.11", "v1.0.11")

    def test_missing_or_duplicate_snapshot_is_rejected(self):
        with self.assertRaises(ValueError):
            plan([release(1)], "v1.0.2", "v1.0.2")
        with self.assertRaises(ValueError):
            plan([release(1), release(1)], "v1.0.1", "v1.0.1")


if __name__ == "__main__":
    unittest.main()
