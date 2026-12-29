import csv
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from xml.etree import ElementTree

import downloads


def asset(number, name, count):
    return dict(id=number, name=name, download_count=count, state="uploaded")


def release(*assets, version="v0.10.0", draft=False):
    return dict(tag_name=version, draft=draft, assets=assets)


class DownloadTests(unittest.TestCase):
    def test_only_installers_are_counted_once_per_asset(self):
        apk = asset(1, "Trame.apk", 7)
        data = [
            release(apk, asset(2, "Trame-v0.10.0-Android.apk", 4),
                    asset(3, "Trame-v0.10.0-macOS-universal.zip", 9),
                    asset(4, "SHA256.txt", 1), asset(5, "sources.zip", 9)),
            release(apk),
            release(asset(6, "Trame.apk", 3), version="v0.9.4"),
            release(asset(7, "Trame.apk", 30), draft=True),
        ]
        self.assertEqual(downloads.totals(data), {
            ("v0.10.0", "Android"): 11, ("v0.10.0", "macOS"): 9, ("v0.9.4", "Android"): 3,
        })

    def test_repeated_runs_replace_only_the_current_day(self):
        with TemporaryDirectory() as root:
            directory = Path(root)
            for day, number in [("01", 4), ("02", 7), ("02", 9)]:
                downloads.snapshot([release(asset(1, "Trame.apk", number))], directory, "2026-01-"+day)
            for day, expected in [("01", "4"), ("02", "9")]:
                with (directory / f"2026-01-{day}.csv").open() as stream:
                    self.assertEqual(next(csv.DictReader(stream))["cumulative_downloads"], expected)
            badge = ElementTree.parse(directory / "downloads.svg")
            self.assertEqual(badge.getroot().get("aria-label"), "Downloads: 9")
            with self.assertRaises(ValueError):
                downloads.snapshot([], directory, "2026-01-03")

    @patch.dict("os.environ", GITHUB_REPOSITORY="example/project", GH_TOKEN="test")
    @patch("downloads.urlopen")
    @patch("downloads.json.load")
    def test_pagination(self, load, fetch):
        load.side_effect = [[release()] * 100, [release()]]
        self.assertEqual(len(list(downloads.releases())), 101)
        self.assertTrue(fetch.call_args.args[0].full_url.endswith("&page=2"))


if __name__ == "__main__":
    unittest.main()
