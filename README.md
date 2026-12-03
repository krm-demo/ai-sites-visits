# ai-sites-visits

A shared, privacy-friendly **visits API for static sites**: one AWS Lambda (Java 21) and one DynamoDB table serve any
number of sites. A site includes one script tag and gets page-view counts by day, country, city, device, system,
browser and language — **no cookies, no IP addresses stored**.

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

## Table `sites-visits`

One table, two kinds of items:

| Item | `pk` | `sk` | Attributes |
|---|---|---|---|
| Site (registry) | `SITE` | site id, e.g. `krm-demo.org` | `origins` (string set), `zone` (IANA time zone) |
| Daily counter | `<site id>#<yyyy-mm-dd>` | `country\|region\|city\|device\|os\|browser\|lang` | `n` (count), `lat`, `lon` (3 decimals) |

A site is just a key: adding one is a registry item, no code and no deploy. The Lambda re-reads the registry every
5 minutes.

## API

Base URL: `https://visits.krm-demo.org` (the same paths also work under `/api/...`).

| Request | Answer |
|---|---|
| `GET /visits.js` | The beacon. Include once per page: `<script src="https://visits.krm-demo.org/visits.js" defer></script>` |
| `GET /hit?l=<lang>&p=<path>` | Counts one page view for the site of the `Origin` header. Always `204`. |
| `GET /stats?days=N` | `N` = 1–92 (default 30). Rows of the site of the `Origin` header; without `Origin`, `?site=<id>` (for reading by hand). |
| `GET /health` | `ok` |

`/stats` answer (`Access-Control-Allow-Origin` is set for registered origins only):

```json
{"site":"krm-demo.org","zone":"America/New_York","today":"2026-12-03","days":7,
 "rows":[{"day":"2026-12-03","country":"ES","region":"Madrid","city":"Madrid","device":"desktop",
          "os":"macOS","browser":"Chrome","lang":"ru","n":2,"lat":40.417,"lon":-3.704}]}
```

`n` counts page views. Fields that CloudFront could not tell are `"-"` (or `null` for coordinates).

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

Performance choices: Java 21 on arm64 with **SnapStart** (cold start ~0.2–0.4 s instead of 1–3 s), the JDK
`url-connection-client` instead of Netty/Apache, no frameworks. A GraalVM native image (custom runtime) is the next
step if the API ever needs Go-like start times; the code needs no change for it.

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
3. For a stats page, `fetch('https://visits.krm-demo.org/stats?days=30')` from the site's own pages.

A site that already has a per-site hourly log counter (`stats.json`, page views by page) keeps it; the two complement
each other.

## Origin

Grew out of the per-site visits API of facade-service-pro.com (Python); the hand-over spec is
[`docs/VISITS-API-HANDOFF.md`](https://github.com/facade-service-pro/website/blob/main/docs/VISITS-API-HANDOFF.md) in that repository.

## License

[Apache License 2.0](LICENSE). Copyright 2026 Oleksiy Kurmanov (krm-demo) — see [NOTICE](NOTICE).
