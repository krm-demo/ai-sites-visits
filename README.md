# ai-sites-visits

A shared, privacy-friendly **visits API for static sites**: one AWS Lambda (Java 21) and one DynamoDB table serve any
number of sites. A site includes one script tag and gets page-view counts by day, country, city, device, system,
browser, language, **page** and **site version** — **no cookies, no IP addresses stored**.

Used by [krm-demo.org](https://krm-demo.org) ([sources](https://github.com/krm-demo/krm-demo-org-site)) and
[facade-service-pro.com](https://facade-service-pro.com) ([sources](https://github.com/facade-service-pro/website)).
Free to use under the [Apache License 2.0](LICENSE); please keep the [NOTICE](NOTICE).

## How it works

```
 page on https://krm-demo.org                  visits.krm-demo.org (CloudFront)          AWS Lambda (Java 21)        DynamoDB
 <script src=".../visits.js">  --GET /hit-->   adds CloudFront-Viewer-Country/City/     --signed (OAC)-->  VisitsHandler  --ADD n 1-->  sites-visits
                               Origin: https://krm-demo.org   Latitude, Is-Mobile-Viewer ...
 stats page                    --GET /stats--> (no caching)                                                         <--Query----
```

- **The API has its own domain and CloudFront** (`visits.krm-demo.org`). CloudFront adds the visitor's approximate place
  and device type as request headers, so the sites' own CloudFront distributions need no change, and sites in other
  AWS accounts can use it too.
- **The site is the page's `Origin`** — the browser sets it, the query cannot choose it. Only registered origins are
  counted; GitHub Pages previews, local files and foreign pages are not.
- **Robots** (by User-Agent) and automated browsers (`navigator.webdriver`) are not counted.
- **A day** is the site's own day: each site has its time zone.
- **A version** is whatever the site calls its build (`v0.4.0.7`, a publish time): the beacon sends it, so the numbers
  show how many visitors, and which, saw each version.

## Table `sites-visits`

One table, two kinds of items:

| Item | `pk` | `sk` | Attributes |
|---|---|---|---|
| Site (registry) | `SITE` | site id, e.g. `krm-demo.org` | `origins` (string set), `zone` (IANA time zone) |
| Daily counter | `<site id>#<yyyy-mm-dd>` | `country\|region\|city\|device\|os\|browser\|lang\|version\|page` | `n` (count), `lat`, `lon` (3 decimals) |

DynamoDB has no columns: an *item* is a set of named *attributes*, and only the key attributes (`pk` = partition key,
`sk` = sort key) are fixed by the table. A site is just a key: adding one is a registry item, no code and no deploy.
The Lambda re-reads the registry every 5 minutes. Counters written before versions or pages were counted read them as `"-"`.

## API

Base URL: `https://visits.krm-demo.org` (the same paths also work under `/api/...`).

| Request | Answer |
|---|---|
| `GET /visits.js` | The beacon. Include once per page: `<script src="https://visits.krm-demo.org/visits.js" defer></script>` |
| `GET /hit?l=<lang>&v=<version>&p=<path>` | Counts one page view for the site of the `Origin` header. Always `204`. |
| `GET /stats?days=N` | `N` = 1–92 (default 30). Rows of the site of the `Origin` header; without `Origin`, `?site=<id>` (for reading by hand). |
| `GET /health` | `ok` |
| `GET /help` (also `/`) | The paths, their parameters and answers, as JSON |

### Headers the API reads

| Header | Set by | Used for |
|---|---|---|
| `Origin` | the browser, on every `fetch` from a page to another domain (e.g. `https://krm-demo.org`) | **which site** `/hit` counts and `/stats` reads; whether `Access-Control-Allow-Origin` is sent back |
| `User-Agent` | the browser | system, browser, robots (not counted) |
| `CloudFront-Viewer-Country`, `-Country-Region-Name`, `-City`, `-Latitude`, `-Longitude` | CloudFront of `visits.krm-demo.org` | place |
| `CloudFront-Is-Mobile-Viewer`, `-Tablet-Viewer`, `-SmartTV-Viewer` | CloudFront | device |

`Origin` is the site parameter of the API: page scripts cannot change it, so a page on one site cannot count visits
for another, and `/hit` has no `site` parameter at all. Origins are matched exactly against the registry
(`https://krm-demo.org` and `https://www.krm-demo.org` are different origins; register both if both serve pages).
A browser sends no `Origin` when a URL is typed in the address bar, hence `?site=<id>` for reading `/stats` by hand.
Tools such as `curl` can send any `Origin` (`curl -H 'Origin: https://krm-demo.org' ...`): it identifies the site for
browsers, it is not a password, and the numbers are public anyway.

Errors are JSON, e.g. `{"error":"days must be a whole number from 1 to 92, got: 500","help":"/help"}`:

| Status | When |
|---|---|
| `400` | `/stats`: `days` not 1–92, an unknown parameter, no site (no registered `Origin` and no `site`), or a `site` other than the `Origin`'s |
| `404` | Unknown path; `/stats` for an unknown `site` or an unregistered `Origin` |
| `403` | A method other than `GET`, `HEAD`, `OPTIONS`: CloudFront refuses it with its own HTML page, the Lambda never sees it (the Lambda itself would answer `405` with `Allow: GET, HEAD, OPTIONS`) |
| `500` | Anything failing inside (e.g. DynamoDB); details go to the Lambda log only |

`/hit` always answers `204`, whatever its parameters: the beacon never reads the answer, and unknown parameters are
ignored so a newer beacon works with an older API. `/visits.js` and `/health` ignore query strings (cache-busters).

`/stats` answer (`Access-Control-Allow-Origin` is set for registered origins only):

```json
{"site":"krm-demo.org","zone":"America/New_York","today":"2026-12-03","days":7,
 "rows":[{"day":"2026-12-03","country":"ES","region":"Madrid","city":"Madrid","device":"desktop",
          "os":"macOS","browser":"Chrome","lang":"ru","version":"v0.4.0.7","page":"/fft.ru.html","n":2,"lat":40.417,"lon":-3.704}]}
```

`n` counts page views. `page` is the path without query and fragment; `/index.html` and `/` are the same page, so a site can group its rows by article. Fields that CloudFront could not tell are `"-"` (or `null` for coordinates).

## Code

Package `org.krmdemo.sitesvisits`:

| Class | What it does |
|---|---|
| `VisitsHandler` | Lambda entry point (function URL, payload 2.0); creates the DynamoDB client once (SnapStart snapshots it) |
| `VisitsApi` | Routing, CORS, `/hit`, `/stats` (days read in parallel on virtual threads), `/visits.js` |
| `Visitor` | Country/region/city/device from CloudFront headers; system and browser from the User-Agent; robots |
| `SiteRegistry`, `Site` | Registered sites by origin and id, cached for 5 minutes; the site's day and key |
| `VisitsStore`, `DynamoVisitsStore` | The table: registry, `ADD n :1`, query of one day |
| `Json` | Tiny JSON writer (no JSON library: a smaller jar starts faster) |

Performance: Java 21 on arm64 with **SnapStart** (cold start ~0.2–0.4 s instead of 1–3 s), the JDK
`url-connection-client` instead of Netty/Apache, no frameworks.

Build and test: `mvn -B verify` (Java 21, Maven 3.9). CI: [.github/workflows/build.yml](.github/workflows/build.yml)
also runs `cfn-lint` on the template.

## Deploy (AWS account owner)

Everything is in [infra/visits-api.yaml](infra/visits-api.yaml) (us-east-1): table, Lambda + `live` alias with SnapStart,
function URL (IAM auth), CloudFront with origin access control, ACM certificate (DNS validation), Route 53 records.

```bash
# 1. Build, upload the jar, create or update the stack (first run ~10 min: certificate + CloudFront)
scripts/deploy.sh <krm-demo.org hosted zone id>

# 2. Register the sites (any time later, no redeploy)
scripts/add-site.sh krm-demo.org           America/New_York https://krm-demo.org
scripts/add-site.sh facade-service-pro.com Europe/Madrid    https://facade-service-pro.com https://www.facade-service-pro.com

# 3. Check
curl -s https://visits.krm-demo.org/health
curl -s "https://visits.krm-demo.org/stats?site=krm-demo.org&days=1"
```

## Connect a site

1. Register its origins: `scripts/add-site.sh <id> <time zone> https://<domain> [https://www.<domain>]`.
2. Add the beacon to every page: `<script src="https://visits.krm-demo.org/visits.js" defer></script>`.
   To count per version, add `data-version="<version>"` (written by the build) or `data-version-json="build-site.json"`
   (a JSON file next to the page with a `version` field; krm-demo.org has one).
3. For a stats page, `fetch('https://visits.krm-demo.org/stats?days=30')` from the site's own pages.

A site that already has a per-site hourly log counter (`stats.json`, page views by page) keeps it; the two complement
each other.

## Possible next steps

- **Release records.** Store each publication of a site (version, time, commit) as an item `pk = "RELEASE#<site id>"`,
  `sk = <publish time>`, so the stats can draw release markers. The source can be the site's deploy workflow, or an
  [S3 event](https://docs.aws.amazon.com/AmazonS3/latest/userguide/EventBridge.html) through EventBridge when the
  release uploads `build-site.json` (same account) — until then the first day a version appears in the counters marks it.
- **Live update signal.** The same release event can be published to
  [AWS AppSync Events](https://docs.aws.amazon.com/appsync/latest/eventapi/event-api-welcome.html), so open pages learn
  about a new version within a second instead of polling.
- **GraalVM native image** for Go-like cold starts, if ever needed.

## License

[Apache License 2.0](LICENSE). Copyright 2026 Oleksiy Kurmanov (krm-demo) — see [NOTICE](NOTICE).
