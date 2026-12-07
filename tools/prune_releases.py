#!/usr/bin/env python3
"""Resolve release versions and retain ten published APKs per channel; keep tags."""
import json
import re
import subprocess
import sys
import time

KEEP = 10
ASSET = "UDP-RDP.apk"


def published(releases, prerelease=False):
    items = [r for r in releases if not r["draft"] and r.get("prerelease", False) == prerelease]
    if any(not r["published_at"] for r in items):
        raise ValueError("Non-draft release has no publication date")
    if len({r["id"] for r in items}) != len(items) or len({r["tag_name"] for r in items}) != len(items):
        raise ValueError("Duplicate release in API snapshot")
    return sorted(items, key=lambda r: (r["published_at"], r["id"]), reverse=True)


def plan(releases, published_tag, latest_tag):
    items = published(releases, "-beta." in published_tag)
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


def resolve_version(releases, channel, code):
    """Stable patch is independent of CI code; codes remain global and increasing."""
    if channel not in ("beta", "releases") or not 1 <= code <= 2100000000:
        raise ValueError("Invalid channel/build code")
    stable = published(releases)
    beta = published(releases, True)
    patches = []
    codes = []
    for r in stable + beta:
        tag = r["tag_name"]
        match = re.fullmatch(r"v1\.0\.(\d+)(?:-beta\.(\d+))?", tag)
        if not match or bool(match[2]) != r.get("prerelease", False):
            raise ValueError(f"Unexpected published release tag: {tag}")
        marker = re.search(r"<!-- udp-rdp-versionCode: (\d+) -->", r.get("body") or "")
        if match[2] and (marker is None or int(marker[1]) != int(match[2])):
            raise ValueError(f"Invalid beta version metadata: {tag}")
        codes.append(int(marker[1]) if marker else int(match[1]))
        if not match[2]:
            patches.append(int(match[1]))
    if not patches or code <= max(codes):
        raise ValueError("Build code is not newer than every published release; refusing reuse")
    patch = max(patches) + 1
    name = f"1.0.{patch}" + (f"-beta.{code}" if channel == "beta" else "")
    return {"code": code, "name": name, "tag": "v" + name}


def main(repo, tag):
    prerelease = "-beta." in tag
    releases = snapshot(repo)
    items = published(releases, prerelease)
    latest = items[0]["tag_name"] if items else None
    if latest != tag:
        print(f"Retention skipped: {tag} is not the latest release ({latest})")
        return
    victims = plan(releases, tag, latest)
    print("Keeping:", ", ".join(r["tag_name"] for r in items[:KEEP]), flush=True)
    for release in victims:
        print("Deleting release only:", release["tag_name"], flush=True)
        gh("--method", "DELETE", f"repos/{repo}/releases/{release['id']}")
        # Limit content mutations on the initial large cleanup.
        time.sleep(1.1)
    remaining = published(snapshot(repo), prerelease)
    if len(remaining) > KEEP:
        raise RuntimeError(f"Retention incomplete: {len(remaining)} published releases remain")
    if tag not in {r["tag_name"] for r in remaining}:
        raise RuntimeError("New release unexpectedly absent")
    print(f"Retention complete: {len(remaining)} published releases; Git tags untouched")


if __name__ == "__main__":
    if len(sys.argv) == 5 and sys.argv[1] == "version":
        _, _, repo, channel, code = sys.argv
        for key, value in resolve_version(snapshot(repo), channel, int(code)).items():
            print(f"{key}={value}")
    elif len(sys.argv) == 3:
        main(*sys.argv[1:])
    else:
        raise SystemExit("Usage: prune_releases.py owner/repo published_tag | version owner/repo channel build_code")
