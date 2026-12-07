import unittest

from prune_releases import plan, published, resolve_version


def release(n, draft=False, uploaded=True):
    return {"id": n, "tag_name": f"v1.0.{n}", "draft": draft,
            "published_at": None if draft else f"2026-12-06T00:{n:02d}:00Z",
            "assets": [{"name": "UDP-RDP.apk", "state": "uploaded" if uploaded else "new", "size": 1}]}


def beta(n, patch=250):
    r = release(n)
    r.update(tag_name=f"v1.0.{patch}-beta.{n}", prerelease=True,
             body=f"<!-- udp-rdp-versionCode: {n} -->")
    return r


class RetentionTest(unittest.TestCase):
    def test_channels_are_independent(self):
        stable = [release(n) for n in range(1, 11)]
        betas = [beta(n) for n in range(11, 24)]
        self.assertEqual([r["id"] for r in plan(stable + betas, "v1.0.250-beta.23", "v1.0.250-beta.23")], [13, 12, 11])
        self.assertEqual(plan(stable + betas, "v1.0.10", "v1.0.10"), [])
        self.assertEqual(len(published(stable + betas, True)), 13)

    def test_stable_patch_independent_of_global_code(self):
        r = release(249)
        r["published_at"] = "2026-12-07T21:00:00Z"
        self.assertEqual(resolve_version([r, beta(251)], "beta", 252),
                         {"code": 252, "name": "1.0.250-beta.252", "tag": "v1.0.250-beta.252"})
        self.assertEqual(resolve_version([r, beta(251)], "releases", 253),
                         {"code": 253, "name": "1.0.250", "tag": "v1.0.250"})
        promoted = dict(r, tag_name="v1.0.250", body="<!-- udp-rdp-versionCode: 253 -->")
        self.assertEqual(resolve_version([promoted], "beta", 254)["name"], "1.0.251-beta.254")
        with self.assertRaises(ValueError):
            resolve_version([promoted], "releases", 252)

    def test_legacy_and_invalid_beta_metadata(self):
        self.assertEqual(resolve_version([release(10)], "releases", 11)["tag"], "v1.0.11")
        bad = beta(20)
        bad["body"] = ""
        with self.assertRaises(ValueError):
            resolve_version([release(10), bad], "beta", 21)
        with self.assertRaises(ValueError):
            resolve_version([release(10)], "main", 21)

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
