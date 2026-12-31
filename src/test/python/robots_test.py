"""python3 -m unittest discover -s src/test/python -p '*_test.py'"""
import datetime as dt
import gzip
import io
import json
import pathlib
import shutil
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).parents[3]
FOLDER = tempfile.mkdtemp()   # as in the zip of scripts/deploy.sh: the program beside the list of networks
for name in ("src/main/python/robots.py", "src/main/resources/hosting-networks.txt"):
    shutil.copy(ROOT / name, FOLDER)
sys.path.insert(0, FOLDER)
import robots  # noqa: E402

GOOGLE = "Mozilla/5.0%20(compatible;%20Googlebot/2.1;%20+http://www.google.com/bot.html)"
CHROME = "Mozilla/5.0%20(Macintosh;%20Intel%20Mac%20OS%20X%2010_15_7)%20Chrome/140.0"


class S3:
    class exceptions:
        class NoSuchKey(Exception):
            pass

    def __init__(self):
        self.files, self.read = {}, []

    def get_object(self, Bucket, Key):
        self.read.append(Key)
        if (Bucket, Key) not in self.files:
            raise self.exceptions.NoSuchKey
        return {"Body": io.BytesIO(self.files[Bucket, Key])}

    def put_object(self, Bucket, Key, Body, **_):
        self.files[Bucket, Key] = Body if isinstance(Body, bytes) else Body.encode()

    def get_paginator(self, _):
        return self

    def paginate(self, Bucket, Prefix, StartAfter):
        yield {"Contents": [{"Key": k} for b, k in sorted(self.files) if b == Bucket and k.startswith(Prefix) and k > StartAfter]}

    def log(self, hour, hash, *rows):
        lines = [json.dumps({"date": hour[:10], "cs-method": "GET", "sc-status": "200", "cs-uri-stem": page, "cs(User-Agent)": agent,
                             **({"asn": asn} if asn else {})}) for page, agent, asn in rows]
        self.files["logs", f"L/E1.{hour}.{hash}.gz"] = gzip.compress("\n".join(lines).encode())


class RobotsTest(unittest.TestCase):
    def run_at(self, s3, day):
        robots.run(s3, "logs", "L/", "ready", "krm-demo.org", dt.datetime.fromisoformat(day + "T12:20:00+00:00"))
        return json.loads(s3.files["ready", "ready/krm-demo.org/robots-7.json"])

    def test_by_name_and_network(self):
        s3 = S3()
        s3.log("2026-12-30-10", "aa", ("/", GOOGLE, "15169"), ("/fft.ru.html", GOOGLE, "15169"), ("/", GOOGLE, "24940"),
               ("/fft.ru.html", "Mozilla/5.0%20(compatible;%20ClaudeBot/1.0)", "16509"), ("/", "curl/8.18.0", "7922"),
               ("/", CHROME, "16509"), ("/", CHROME, "7922"), ("/site.css", GOOGLE, "15169"))
        r = self.run_at(s3, "2026-12-31")
        self.assertEqual(r["robots"], [
            {"name": "Googlebot", "kind": "search", "n": 3, "pages": 2, "last": "2026-12-30", "checked": 0.67},
            {"name": "ClaudeBot", "kind": "ai", "n": 1, "pages": 1, "last": "2026-12-30", "checked": None}])
        self.assertEqual((r["tools"], r["disguised"], r["networks"], r["since"]), (1, 1, True, "2026-12-30"))

    def test_logs_without_networks(self):
        s3 = S3()
        s3.log("2026-12-30-10", "aa", ("/", GOOGLE, None), ("/", CHROME, None))
        r = self.run_at(s3, "2026-12-31")
        self.assertIsNone(r["robots"][0]["checked"])
        self.assertEqual((r["disguised"], r["networks"]), (0, False))

    def test_every_file_is_counted_once_also_a_late_one(self):
        s3 = S3()
        s3.log("2026-12-30-10", "aa", ("/", GOOGLE, None))
        self.run_at(s3, "2026-12-31")
        s3.log("2026-12-30-09", "bb", ("/", GOOGLE, None))
        s3.log("2026-12-31-10", "cc", ("/", GOOGLE, None))
        self.assertEqual(self.run_at(s3, "2026-12-31")["robots"][0]["n"], 3)
        s3.read.clear()
        self.assertEqual(self.run_at(s3, "2026-12-31")["robots"][0]["n"], 3)
        self.assertEqual(s3.read, ["state/robots-krm-demo.org.json"], "no log is read twice")

    def test_the_first_match_is_the_most_exact(self):
        self.assertEqual(robots.who("Mozilla/5.0 AdsBot-Google (+http://www.google.com/adsbot.html)", 15169), ("Google Ads", "other", True))
        self.assertEqual(robots.who("LinkedInBot/1.0 (compatible; Mozilla/5.0)", 14413), ("LinkedIn", "preview", True))
        self.assertEqual(robots.who("", None), (None, "tools", None))
        self.assertIsNone(robots.who("Mozilla/5.0 (iPhone; CPU iPhone OS 19_0) Version/19.0 Safari/604.1 [LinkedInApp]", 7922))


if __name__ == "__main__":
    unittest.main()
