"""Aggregate public GitHub release assets. No client or visitor data."""
import csv
import json
import os
import re
import sys
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path
from urllib.request import Request, urlopen


def releases():
    repo = os.environ["GITHUB_REPOSITORY"]
    for page in range(1, 1001):
        request = Request(
            f"https://api.github.com/repos/{repo}/releases?per_page=100&page={page}",
            headers={"Authorization": "Bearer " + os.environ["GH_TOKEN"],
                     "Accept": "application/vnd.github+json"},
        )
        with urlopen(request, timeout=20) as response:
            batch = json.load(response)
        yield from batch
        if len(batch) < 100:
            return
    raise RuntimeError("Too many releases")


def totals(records):
    counts = Counter()
    seen = set()
    for release in records:
        if release["draft"]:
            continue
        version = release["tag_name"]
        if not re.fullmatch(r"v?\d+\.\d+\.\d+(?:[-+][\w.+-]+)?", version):
            continue
        for asset in release["assets"]:
            if asset["state"] != "uploaded" or asset["id"] in seen:
                continue
            seen.add(asset["id"])
            name = asset["name"].lower()
            if name.endswith(".apk"):
                platform = "Android"
            elif name.endswith(".zip") and "macos" in name:
                platform = "macOS"
            else:
                continue
            counts[version, platform] += asset["download_count"]
    if not counts:
        raise ValueError("No Trame installers found")
    return counts


def snapshot(records, directory, day):
    counts = totals(records)
    directory.mkdir(parents=True, exist_ok=True)
    with (directory / f"{day}.csv").open("w", newline="") as stream:
        writer = csv.writer(stream, lineterminator="\n")
        writer.writerow(["version", "platform", "cumulative_downloads"])
        for (version, platform), count in sorted(counts.items()):
            writer.writerow([version, platform, count])
    total = sum(counts.values())
    (directory / "downloads.svg").write_text(f"""<svg xmlns="http://www.w3.org/2000/svg" width="160" height="22" role="img" aria-label="Downloads: {total}">
  <rect width="160" height="22" rx="5" fill="#30282e"/>
  <path d="M88 0h67q5 0 5 5v12q0 5-5 5H88z" fill="#ffad97"/>
  <g font-family="Verdana,sans-serif" font-size="12" text-anchor="middle">
    <text x="44" y="15" fill="white">downloads</text>
    <text x="124" y="15" fill="#24151b">{total:,}</text>
  </g>
</svg>
""", encoding="utf-8")
    print(f"{day} UTC · {total} installer downloads")


if __name__ == "__main__":
    snapshot(releases(), Path(sys.argv[1]), datetime.now(timezone.utc).date())
