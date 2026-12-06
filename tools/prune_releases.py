#!/usr/bin/env python3
"""Keep the ten most recently published releases; never delete Git tags."""
import json
import subprocess
import sys
import time

KEEP = 10
ASSET = "UDP-RDP.apk"


def published(releases):
    items = [r for r in releases if not r["draft"]]
    if any(not r["published_at"] for r in items):
        raise ValueError("Non-draft release has no publication date")
    if len({r["id"] for r in items}) != len(items) or len({r["tag_name"] for r in items}) != len(items):
        raise ValueError("Duplicate release in API snapshot")
    return sorted(items, key=lambda r: (r["published_at"], r["id"]), reverse=True)


def plan(releases, published_tag, latest_tag):
    items = published(releases)
    # A rerun of an old workflow must not change retention.
    if published_tag != latest_tag:
        return []
    keep = items[:KEEP]
    current = next((r for r in keep if r["tag_name"] == published_tag), None)
    if current is None:
        raise ValueError("New release is not in the protected set")
    if not any(a["name"] == ASSET and a["state"] == "uploaded" and a["size"] > 0
               for a in current["assets"]):
        raise ValueError("New release does not contain a complete unified APK")
    return items[KEEP:]


def gh(*args):
    return subprocess.check_output(["gh", "api", *args], text=True)


def snapshot(repo):
    pages = json.loads(gh("--paginate", "--slurp", f"repos/{repo}/releases?per_page=100"))
    return [release for page in pages for release in page]


def main(repo, tag):
    latest = json.loads(gh(f"repos/{repo}/releases/latest"))["tag_name"]
    if latest != tag:
        print(f"Retention skipped: {tag} is not the latest release ({latest})")
        return
    releases = snapshot(repo)
    victims = plan(releases, tag, latest)
    print("Keeping:", ", ".join(r["tag_name"] for r in published(releases)[:KEEP]), flush=True)
    for release in victims:
        print("Deleting release only:", release["tag_name"], flush=True)
        gh("--method", "DELETE", f"repos/{repo}/releases/{release['id']}")
        # Limit content mutations on the initial large cleanup.
        time.sleep(1.1)
    remaining = published(snapshot(repo))
    if len(remaining) > KEEP:
        raise RuntimeError(f"Retention incomplete: {len(remaining)} published releases remain")
    if tag not in {r["tag_name"] for r in remaining}:
        raise RuntimeError("New release unexpectedly absent")
    print(f"Retention complete: {len(remaining)} published releases; Git tags untouched")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("Usage: prune_releases.py owner/repo published_tag")
    main(*sys.argv[1:])
