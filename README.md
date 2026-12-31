# ai-sites-visits

A shared, privacy-friendly **visits API for static sites**: one AWS Lambda (Java 21) and one DynamoDB table serve any
number of sites. A site includes one script tag and gets page-view counts by day, country, city, device, system,
browser, language, **page** and **site version**, and the time that each section of a page is on the screen — **no cookies,
no IP addresses stored**.

Used by [krm-demo.org](https://krm-demo.org) ([sources](https://github.com/krm-demo/krm-demo-org-site)) and
[facade-service-pro.com](https://facade-service-pro.com) ([sources](https://github.com/facade-service-pro/website)).
Free to use under the [Apache License 2.0](LICENSE); please keep the [NOTICE](NOTICE).

## How it works

```
 page on https://krm-demo.org                  visits.krm-demo.org (CloudFront)          AWS Lambda (Java 21)        DynamoDB
 <script src=".../visits.js">  --GET /hit-->   adds CloudFront-Viewer-Country/City/     --signed (OAC)-->  VisitsHandler  --ADD n 1-->  sites-visits
                               Origin: https://krm-demo.org   Latitude, Is-Mobile-Viewer ...
 every page, stats pages       --GET /ready/...-->  S3 bucket with ready files  <--once an hour-- Lambda counts          <--Query----
 <script src=".../reading.js"> --GET /read-->                                                                       --ADD-->
```

- **The API has its own domain and CloudFront** (`visits.krm-demo.org`). CloudFront adds the visitor's approximate place
  and device type as request headers, so the sites' own CloudFront distributions need no change, and sites in other
  AWS accounts can use it too.
- **The site is the page's `Origin`** — the browser sets it, the query cannot choose it. Only registered origins are
  counted; local files and foreign pages are not. A preview, such as krm-demo.github.io,
  is a site of its own, so trying a page out does not raise the numbers of the real one.
- **People and programs** are counted apart: [who came](#people-and-robots).
- **A day** is the site's own day: each site has its time zone.
- **A version** is whatever the site calls its build (`v0.4.0.7`, a publish time): the beacon sends it, so the numbers
  show how many visitors, and which, saw each version.
- **Readers never make the service count.** Once an hour a schedule counts the numbers of every site and puts them into
  files ([Ready files](#ready-files)); readers get those from CloudFront. When the Lambda or the table is down, the files of
  the last hour are still there.
- **A flood stays small.** The Lambda runs at most 20 requests at a time, about 200 a second; more are refused (`429`) and not
  counted, the page does not wait for the answer, and the other functions of the account keep their share.

## Table `sites-visits`

One table, several kinds of items:

| Item | `pk` | `sk` | Attributes |
|---|---|---|---|
| Site (registry) | `SITE` | site id, e.g. `krm-demo.org` | `origins` (string set), `zone` (IANA time zone), optional `least` (reading times) |
| Finished day | `<site id>#totals` | `yyyy-mm-dd` | `n`: all page views of that day |
| Reading times | `<site id>#reading#<yyyy-mm-dd>` | `page\|lang\|key of the section list` | sums and buckets, see `Reading.java` |
| Links followed | `<site id>#reading#<yyyy-mm-dd>` | `page\|lang\|go\|target` | `n` |
| Daily counter | `<site id>#<yyyy-mm-dd>` | `country\|region\|city\|device\|os\|browser\|lang\|version\|page` | `n` (count), `lat`, `lon` (3 decimals) |

DynamoDB has no columns: an *item* is a set of named *attributes*, and only the key attributes (`pk` = partition key,
`sk` = sort key) are fixed by the table. A site is just a key: adding one is a registry item, no code and no deploy.
The Lambda re-reads the registry every 5 minutes. Counters written before versions or pages were counted read them as `"-"`.

## API

Base URL: `https://visits.krm-demo.org` (the same paths also work under `/api/...`).

| Request | Answer |
|---|---|
| `GET /visits.js` | The beacon. Include once per page: `<script src="https://visits.krm-demo.org/visits.js" async></script>` |
| `GET /hit?l=<lang>&v=<version>&p=<path>` | Counts one page view for the site of the `Origin` header. Always `204`. |
| `GET /stats?days=N` | `N` = 1–92 (default 30). Rows of the site of the `Origin` header; without `Origin`, `?site=<id>` (for reading by hand). |
| `GET /ready/<site id>/<file>.json` | The numbers, counted once an hour, see [Ready files](#ready-files). Any page may read them. |
| `GET /reading.js` | The script that measures reading times: `<script src="https://visits.krm-demo.org/reading.js" async></script>` |
| `GET /read?p=<path>&l=<lang>&k=<key>&t=<time>&s=<sections>` | Adds the reading times of one opened page. Always `204`. |
| `GET /health` | `ok` |
| `GET /help` (also `/`) | The paths, their parameters and answers, as JSON |

### Headers the API reads

| Header | Set by | Used for |
|---|---|---|
| `Origin` | the browser, on every `fetch` from a page to another domain (e.g. `https://krm-demo.org`) | **which site** `/hit` counts and `/stats` reads; whether `Access-Control-Allow-Origin` is sent back |
| `User-Agent` | the browser | system, browser, robots |
| `CloudFront-Viewer-ASN`, `X-Forwarded-For` | CloudFront | programs on rented computers; how many different visitors (the address is not kept) |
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

CloudFront keeps `/stats` for an hour. It answers at most 20 000 rows, the newest days first (`all_rows` then says how many
there are); the ready files have the sums of all of them. For a page, take the ready files: they are small and always there.

### Ready files

`https://visits.krm-demo.org/ready/<site id>/<file>`; `<days>` is 7, 30 or 92, `counted` in each file says when.

| File | What is in it |
|---|---|
| `totals.json` | Page views today, in 7 and 30 days and of all time, different visitors: small, for a line on every page |
| `summary-<days>.json` | Page views per day, page, country, city, device, system, browser, language and version |
| `pages-<days>.json` | The same for each of the 100 most read pages apart |
| `reading-<days>.json` | [Reading times](#reading-times) per page and section |
| `robots-<days>.json` | [Robots by name](#people-and-robots), krm-demo.org only |

Their size depends on how many pages and places there are, not on how many people came.

## Reading times

`reading.js` tells how long each section of a page was on the screen.

- **What counts.** Sections begin at `main h2[id]` (`data-sections` changes that); what stands before the first one is section
  `top`. Every second goes to the section that fills most of the screen, only while the page is visible and the reader has
  moved, touched or typed something in the last 30 seconds. A page that nobody touches is not counted, so an automatic
  browser that only opens it leaves no trace. A section is *reached* when it was in view for a second.
- **What is sent.** One `GET /read` when the page is hidden or closed: `s=1::35,2::74` is "section 1, 35 seconds, section 2,
  74 seconds". When the reader comes back, the next request says what was told before (`1:35:50`), so nobody is counted twice.
  `GET`, because CloudFront signs requests to the Lambda and a `POST` would need a hash of its body in a header, which
  `sendBeacon` cannot send.
- **What is kept.** Sums and 15 buckets of time per page, language and list of sections, one item a day: no reader, no place,
  no device. The item does not grow with the number of readers. `k` is a hash of the list of section ids: when an article gets
  another section, its numbers start anew instead of being mixed with the old ones.
- **Who is left alone.** Readers with Global Privacy Control, robots, pages of sites that are not registered.
- **What everybody sees.** `ready/<site id>/reading-<days>.json`, counted once an hour. A page or section with fewer than 10
  readers shows no number (`LEAST=1 scripts/add-site.sh ...` changes that for a site).
- **What the owner sees.** Every minute the numbers of that moment, page views too, with nothing left out, go into the folder
  `krm-demo-org-tips/reading/` of [private.krm-demo.org](https://private.krm-demo.org), which opens after a sign-in with GitHub
  to those who may read that private repository.

`data-root="./"` says where the site starts when it is not at the root of its domain; `data-links` counts also which links
readers follow from the page.

```json
{"site":"krm-demo.org","zone":"America/New_York","today":"2026-12-31","counted":"2026-12-31T17:02:09Z","days":30,"least":10,
 "pages":[{"page":"/fft.ru.html","lang":"ru","key":"0a1b2c3d","opens":124,"median":245,
           "sections":[{"i":0,"reached":119,"median":21},{"i":1,"reached":7,"median":null}],"links":[["/steiner3d.html",12]]}]}
```

## People and robots

Three kinds of guests, never mixed:

- **People** are the page views of `/hit`: a browser ran the script, says nothing of being a robot and does not come from a
  network that rents out computers ([`hosting-networks.txt`](src/main/resources/hosting-networks.txt)). A reader whose VPN
  leaves such a network is lost; the networks known for VPN and private browsing are not on the list.
- **Different visitors.** The pages of one visitor on one day are one visit. The address and the browser are mixed with a random number of
  the day into a hash, and of the hash only one of 512 registers and a count of zeros is kept (HyperLogLog, `People`). So
  the table says how many different visitors there were, about 5% off, but not who: there is no address, no hash and no list in it. The
  random number is replaced every day, so a visitor of two days counts on both, and `visitors` of a week is the sum of its days.
  An office behind one address with the same browser counts as one.
- **Robots** rarely run scripts, so they are counted from the access logs of CloudFront, which have no IP address
  ([`robots.py`](src/main/python/robots.py), once an hour): search engines, AI assistants and link previews by name. Anybody can
  borrow a name, so `checked` says which part of the requests came from the network of the robot's owner; `null` where the
  logs have no network (the field `asn`) or the owner's networks are not known for sure. `tools` are programs that say so
  without a known name, `disguised` those that call themselves a browser on a rented computer.

`summary-<days>.json` says in `robots` and `programs` how many calls of the script were left out for these reasons. Reading times
need a hand that scrolls or touches, so programs hardly get into them.

```json
{"site":"krm-demo.org","counted":"2026-12-31T17:32:11Z","days":30,"since":"2026-11-19","networks":true,
 "robots":[{"name":"Googlebot","kind":"search","n":412,"pages":36,"last":"2026-12-31","checked":0.98}],"tools":730,"disguised":214}
```

## Code

Package `org.krmdemo.sitesvisits`:

| Class | What it does |
|---|---|
| `VisitsHandler` | Lambda entry point (function URL, payload 2.0); creates the DynamoDB client once (SnapStart snapshots it) |
| `VisitsApi` | Routing, CORS, `/hit`, `/stats` (days read in parallel on virtual threads), `/visits.js` |
| `Visitor` | Country/region/city/device from CloudFront headers; system and browser from the User-Agent; robots |
| `SiteRegistry`, `Site` | Registered sites by origin and id, cached for 5 minutes; the site's day and key |
| `Totals`, `Summary`, `Reading` | Totals per day, sums for a stats page, reading times |
| `People` | Different visitors without a list of them; networks of programs |
| `SideBySide` | Reads many days, five at a time over the same five connections |
| `VisitsStore`, `DynamoVisitsStore` | The table: registry, `ADD n :1`, query of one day |
| `Json` | Tiny JSON writer (no JSON library: a smaller jar starts faster) |

Performance: Java 21 on arm64 with **SnapStart** (cold start ~0.2–0.4 s instead of 1–3 s), the JDK
`url-connection-client` instead of Netty/Apache, no frameworks.

Build and test: `mvn -B verify` (Java 21, Maven 3.9). CI: [.github/workflows/build.yml](.github/workflows/build.yml)
also runs `cfn-lint` on the template.

## Deploy

**A merge to `main` deploys.** The job `deploy` of [build.yml](.github/workflows/build.yml) uploads the tested jar, updates the
stack `ai-sites-visits` from [infra/visits-api.yaml](infra/visits-api.yaml) (us-east-1: table, Lambdas, CloudFront with its
cache rules, alarms, certificate, DNS records), and then asks the API a few questions; the times are in the summary of the run.

GitHub signs in to AWS without stored keys. What it may do is in [infra/github.yaml](infra/github.yaml), a stack that only the
account owner changes: upload a jar, ask CloudFormation to update this one stack, register sites. It cannot read or write a
counter, delete the table, or touch the domain, the certificate or anything else in the account. The same stack holds the
alarm topic with the owner's mail address, which is a parameter and not in this repository:

```bash
aws cloudformation deploy --region us-east-1 --stack-name ai-sites-visits-github \
  --template-file infra/github.yaml --capabilities CAPABILITY_NAMED_IAM --parameter-overrides AlarmEmail=<address>
```

That command needs credentials that CloudFormation can pass on. Where it answers "The security token included in the request is
invalid", `scripts/owner-stack-as-json.py <account>` prints the same role, limit and topic with every reference resolved, to be
made with IAM and SNS directly; so it was done on 2026-12-31 in the account of krm-demo.org, where the stack does not exist.

Three alarms write there: more than 50 000 requests to krm-demo.org in an hour, more than 100 requests refused by the API in
5 minutes, and ready files that were not renewed for half an hour.

In an account without the stack, `ai-sites-visits` is made once by hand, from the same template with the parameters `HostedZoneId`,
`CodeBucket` and `CodeKey` (about 10 minutes: certificate and CloudFront).

```bash
# Register a site (any time, no redeploy)
scripts/add-site.sh krm-demo.org           America/New_York https://krm-demo.org
scripts/add-site.sh facade-service-pro.com Europe/Madrid    https://facade-service-pro.com https://www.facade-service-pro.com

# Check
curl -s https://visits.krm-demo.org/health
curl -s https://visits.krm-demo.org/ready/krm-demo.org/totals.json
```

## Connect a site

1. Register its origins: `scripts/add-site.sh <id> <time zone> https://<domain> [https://www.<domain>]`.
2. Add the beacon to every page: `<script src="https://visits.krm-demo.org/visits.js" async></script>`.
   To count per version, add `data-version="<version>"` (written by the build) or `data-version-json="build-site.json"`
   (a JSON file next to the page with a `version` field; krm-demo.org has one).
3. For a line with the numbers on every page, `fetch('https://visits.krm-demo.org/ready/<id>/totals.json')`; for a stats page,
   `summary-30.json` beside it.
4. Load the scripts with `async`, as here: a page then never waits for them.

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
