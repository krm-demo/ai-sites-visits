"""Which robots open the pages of a site: counted once an hour from its CloudFront access logs.

A robot rarely runs the scripts of a page, so visits.js cannot see it; the logs hold every request. The logs have no IP
address. Search engines and AI assistants are listed by name. A name is easy to fake, so where the logs say the network of
the visitor (the field "asn") it is compared with the network of the robot's owner.

Writes ready/<site>/robots-<days>.json: {site, counted, days, since, networks, robots: [{name, kind, n, pages, last, checked}],
tools, disguised}. The counts of each day are kept in state/robots-<site>.json, beside the files that everybody can read.
"""
import datetime as dt
import gzip
import json
import os
import pathlib
from concurrent.futures import ThreadPoolExecutor

KEEP_DAYS, MOST_FILES, PERIODS = 92, 8000, (7, 30, 92)

# (words in the User-Agent, name, kind, networks of the owner; none where they are not known for sure). The first match counts.
ROBOTS = [
    ("google-inspectiontool", "Google Search Console", "search", (15169,)),
    ("adsbot-google", "Google Ads", "other", (15169,)),
    ("googleother", "GoogleOther", "ai", (15169,)),
    ("google-notebooklm", "Google NotebookLM", "ai", ()),
    ("google-cloudvertexbot", "Google Vertex AI", "ai", ()),
    ("googlebot", "Googlebot", "search", (15169,)),
    ("bingbot", "Bing", "search", (8075,)),
    ("yandex", "Yandex", "search", (13238, 208722)),
    ("duckduckbot", "DuckDuckGo", "search", ()),
    ("duckassistbot", "DuckAssist", "ai", ()),
    ("applebot", "Applebot", "search", (714, 6185)),
    ("baiduspider", "Baidu", "search", ()),
    ("seznambot", "Seznam", "search", ()),
    ("exasearchbot", "Exa", "ai", ()),
    ("oai-searchbot", "ChatGPT Search", "ai", ()),
    ("chatgpt-user", "ChatGPT", "ai", ()),
    ("gptbot", "GPTBot (OpenAI)", "ai", ()),
    ("claude-searchbot", "Claude Search", "ai", ()),
    ("claudebot", "ClaudeBot", "ai", ()),
    ("claude-", "Claude", "ai", ()),
    ("perplexity", "Perplexity", "ai", ()),
    ("mistralai", "Mistral", "ai", ()),
    ("meta-external", "Meta AI", "ai", (32934,)),
    ("bytespider", "Bytespider", "ai", ()),
    ("ccbot", "Common Crawl", "ai", ()),
    ("amazonbot", "Amazonbot", "ai", (14618, 16509)),
    ("linkedinbot", "LinkedIn", "preview", (14413,)),
    ("facebookexternalhit", "Facebook", "preview", (32934,)),
    ("whatsapp", "WhatsApp", "preview", (32934,)),
    ("telegrambot", "Telegram", "preview", (62041, 62014, 59930)),
    ("twitterbot", "X (Twitter)", "preview", (13414,)),
    ("slack", "Slack", "preview", (14618, 16509)),
    ("discordbot", "Discord", "preview", ()),
    ("archive.org_bot", "Internet Archive", "other", ()),
    ("ahrefsbot", "Ahrefs", "other", ()),
    ("semrushbot", "Semrush", "other", ()),
]
TOOLS = ("bot", "crawl", "spider", "slurp", "preview", "headless", "scan", "monitor", "lighthouse", "curl", "wget", "python",
         "java/", "okhttp", "go-http", "node", "axios", "ruby", "perl", "(compatible)")
HOSTING = {int(line.split()[0]) for line in pathlib.Path(__file__).with_name("hosting-networks.txt").read_text().splitlines()
           if line.strip() and not line.startswith("#")}


def who(agent, network):
    """(name, kind, checked) of a robot, (None, "tools" or "disguised", None) of a program, None for a reader."""
    agent = agent.lower()
    for word, name, kind, networks in ROBOTS:
        if word in agent:
            return name, kind, network in networks if networks and network else None
    if len(agent) < 12 or any(word in agent for word in TOOLS):
        return None, "tools", None
    if network in HOSTING:
        return None, "disguised", None
    return None


def openings(body):
    """The pages opened in one log file: (day, page, User-Agent, network)."""
    for line in gzip.decompress(body).decode("utf-8", "replace").splitlines():
        if not line.startswith("{"):
            continue
        r = json.loads(line)
        page = str(r.get("cs-uri-stem", ""))
        if r.get("cs-method") != "GET" or str(r.get("sc-status")) not in ("200", "304") or page in ("/error.html", "/404.html"):
            continue
        if page == "/" or page.endswith(".html"):
            asn = str(r.get("asn", ""))
            yield r["date"], page, str(r.get("cs(User-Agent)", "")).replace("%20", " "), int(asn) if asn.isdigit() else None


def count(days, found):
    """Adds openings to {day: {name: {kind, n, last pages, checked, wrong}}}."""
    for day, page, agent, network in found:
        robot = who(agent, network)
        today = days.setdefault(day, {})
        if network:
            today["+networks"] = {"n": 1}
        if robot is None:
            continue
        name, kind, checked = robot
        of = today.setdefault(name or "+" + kind, {"kind": kind, "n": 0, "pages": []})
        of["n"] += 1
        if name and page not in of["pages"] and len(of["pages"]) < 200:
            of["pages"].append(page)
        if checked is not None:
            of["true" if checked else "false"] = of.get("true" if checked else "false", 0) + 1


def report(days, period, today):
    first = (today - dt.timedelta(days=period - 1)).isoformat()
    robots, sums = {}, {"+tools": 0, "+disguised": 0, "+networks": 0}
    for day in sorted(d for d in days if d >= first):
        for name, of in days[day].items():
            if name in sums:
                sums[name] += of["n"]
                continue
            r = robots.setdefault(name, {"name": name, "kind": of["kind"], "n": 0, "pages": set(), "true": 0, "false": 0})
            r["n"] += of["n"]
            r["pages"].update(of["pages"])
            r["true"] += of.get("true", 0)
            r["false"] += of.get("false", 0)
            r["last"] = day
    out = []
    for r in sorted(robots.values(), key=lambda r: (-r["n"], r["name"])):
        known = r["true"] + r["false"]
        out.append({"name": r["name"], "kind": r["kind"], "n": r["n"], "pages": len(r["pages"]), "last": r["last"],
                    "checked": round(r["true"] / known, 2) if known else None})
    return {"networks": sums["+networks"] > 0, "robots": out, "tools": sums["+tools"], "disguised": sums["+disguised"]}


def run(s3, logs, folder, ready, site, now):
    key = f"state/robots-{site}.json"
    try:
        state = json.loads(s3.get_object(Bucket=ready, Key=key)["Body"].read())
    except s3.exceptions.NoSuchKey:
        state = {"days": {}, "done": [], "from": ""}
    done = set(state["done"])
    new = []
    # <distribution>.<yyyy-mm-dd-hh>.<hash>.gz: files of an hour may come up to a day late, so the last two days are listed again
    for page in s3.get_paginator("list_objects_v2").paginate(Bucket=logs, Prefix=folder, StartAfter=folder + state["from"]):
        new += [name for o in page.get("Contents", []) if (name := o["Key"][len(folder):]) and name not in done]
    new = sorted(new)[:MOST_FILES]
    with ThreadPoolExecutor(16) as pool:
        for found in pool.map(lambda name: list(openings(s3.get_object(Bucket=logs, Key=folder + name)["Body"].read())), new):
            count(state["days"], found)
    done.update(new)
    if done:
        last = max(done).split(".")[1][:10]
        state["from"] = min(done).split(".")[0] + "." + (dt.date.fromisoformat(last) - dt.timedelta(days=2)).isoformat()
    state["done"] = sorted(name for name in done if name > state["from"])
    state["days"] = {day: state["days"][day] for day in sorted(state["days"])[-KEEP_DAYS:]}
    s3.put_object(Bucket=ready, Key=key, Body=json.dumps(state, separators=(",", ":")), ContentType="application/json")
    for period in PERIODS:
        body = {"site": site, "counted": now.strftime("%Y-%m-%dT%H:%M:%SZ"), "days": period, "since": min(state["days"], default=None),
                **report(state["days"], period, now.date())}
        s3.put_object(Bucket=ready, Key=f"ready/{site}/robots-{period}.json", Body=json.dumps(body, ensure_ascii=False, separators=(",", ":")).encode(),
                      ContentType="application/json", CacheControl="public, max-age=300, s-maxage=600")
    return {"files": len(new), "days": len(state["days"])}


def handler(event, context):
    import boto3
    from botocore.config import Config
    env = os.environ
    return run(boto3.client("s3", config=Config(max_pool_connections=16)), env["LOGS"], env["FOLDER"], env["READY"], env["SITE"],
               dt.datetime.now(dt.timezone.utc))
