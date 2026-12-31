package org.krmdemo.sitesvisits;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.IntStream;

/**
 * The visits API, independent of AWS Lambda (so it can be tested without it).
 *
 * <ul>
 *   <li>{@code GET /hit?l=<lang>&v=<version>&p=<path>} — one page view; the site is taken from the {@code Origin} header,
 *       never from the query, so no page can write into another site's numbers. Answers 204.</li>
 *   <li>{@code GET /stats?days=N} (1–92) — daily rows of the site of the {@code Origin} header
 *       (or of {@code ?site=<id>} when there is no Origin, for reading by hand).</li>
 *   <li>{@code GET /totals} — page views today, in 7 and 30 days and of all time, for a line on every page.</li>
 *   <li>{@code GET /summary?days=N&page=<path>} — the rows of {@code /stats} added up for a stats page.</li>
 *   <li>{@code GET /read?p=<path>&l=<lang>&k=<key>&t=<time>&s=<sections>} — how long the sections of a page were on the
 *       screen; the site is that of the {@code Origin}. Answers 204.</li>
 *   <li>{@code GET /reading?days=7|30|92} — these times per page and section, from an answer that is counted once an hour
 *       at most and kept for everybody. {@link #freshReading} counts them now: only from inside, never by a request.</li>
 *   <li>{@code GET /visits.js}, {@code GET /reading.js} — the beacon scripts, a line each to include.</li>
 *   <li>{@code GET /health} — "ok".</li>
 *   <li>{@code GET /help} (also {@code /}) — this list as JSON.</li>
 * </ul>
 * The same paths also work with an {@code /api} prefix. Errors are JSON: {@code {"error":"...","help":"/help"}}
 * with 400 (wrong or unknown parameter), 404, 405 or 500; behind CloudFront a method other than GET, HEAD, OPTIONS
 * never gets here (CloudFront answers 403). {@code /hit} always answers 204: the beacon never reads it.
 */
public final class VisitsApi {

    /** An HTTP answer. */
    public record Response(int status, Map<String, String> headers, String body) {
    }

    static final int MAX_DAYS = 92;
    static final int DEFAULT_DAYS = 30;
    /** The most rows that {@code /stats} answers: Lambda refuses to answer more than 6 MB. */
    static final int MAX_ROWS = 20_000;
    static final Set<String> STATS_PARAMS = Set.of("days", "site");
    static final Set<Integer> READING_DAYS = Set.of(7, 30, MAX_DAYS);
    static final Set<String> SUMMARY_PARAMS = Set.of("days", "page", "site");
    static final Set<String> TOTALS_PARAMS = Set.of("site");
    /** Answers that are the same for everybody: CloudFront keeps them for this long, so do browsers. */
    static final String SHARED = "public, max-age=120";
    static final String ALLOWED_METHODS = "GET, HEAD, OPTIONS";

    /** A request the API refuses, with its HTTP status and a message for the caller. */
    static final class Refusal extends RuntimeException {
        final int status;

        Refusal(int status, String message) {
            super(message, null, false, false);
            this.status = status;
        }
    }

    private static final String HELP = Json.write(help());

    private final VisitsStore store;
    private final SiteRegistry sites;
    private final Supplier<Instant> clock;
    private final String beacon;
    private final String readingBeacon;
    /** Reading times of finished days, by partition key. */
    private final Map<String, List<VisitsStore.Numbers>> finished = new ConcurrentHashMap<>();
    static final int MOST_FINISHED = 1000;

    public VisitsApi(VisitsStore store, Supplier<Instant> clock) {
        this.store = store;
        this.clock = clock;
        this.sites = new SiteRegistry(store, clock);
        this.beacon = resource("/visits.js");
        this.readingBeacon = resource("/reading.js");
    }

    /** The site registry (for tests and for a forced refresh). */
    public SiteRegistry sites() {
        return sites;
    }

    /**
     * Answers one request.
     *
     * @param method  HTTP method
     * @param path    request path ({@code /hit}, {@code /api/stats}, ...)
     * @param headers request headers, names in lower case
     * @param query   query parameters
     */
    public Response handle(String method, String path, Map<String, String> headers, Map<String, String> query) {
        try {
            return route(method, path, headers, query);
        } catch (RuntimeException e) {
            // Logged for CloudWatch; the caller gets JSON instead of Lambda's bare "Internal Server Error".
            System.err.println("ERROR " + method + " " + path + ": " + e);
            e.printStackTrace();
            return error(500, "internal error");
        }
    }

    private Response route(String method, String path, Map<String, String> headers, Map<String, String> query) {
        String route = path == null ? "" : path.replaceFirst("^/api(?=/|$)", "");
        String origin = headers.get("origin");
        Optional<Site> fromOrigin = sites.byOrigin(origin);
        if ("OPTIONS".equalsIgnoreCase(method)) {
            return cors(fromOrigin, origin, new Response(204, preflightHeaders(), ""));
        }
        if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) {
            Response r = error(405, "method not allowed: " + method + " (use GET)");
            Map<String, String> h = new LinkedHashMap<>(r.headers());
            h.put("allow", ALLOWED_METHODS);
            return new Response(405, h, r.body());
        }
        return switch (route) {
            case "/hit" -> cors(fromOrigin, origin, hit(fromOrigin, headers, query));
            case "/stats" -> cors(fromOrigin, origin, refusable(() -> stats(fromOrigin, origin, query)));
            case "/totals" -> cors(fromOrigin, origin, refusable(() -> totals(fromOrigin, origin, query)));
            case "/summary" -> cors(fromOrigin, origin, refusable(() -> summary(fromOrigin, origin, query)));
            case "/read" -> cors(fromOrigin, origin, read(fromOrigin, headers, query));
            case "/reading" -> cors(fromOrigin, origin, refusable(() -> reading(fromOrigin, origin, query)));
            case "/visits.js" -> script(beacon);
            case "/reading.js" -> script(readingBeacon);
            case "/health" -> new Response(200, Map.of("content-type", "text/plain", "cache-control", "no-store"), "ok");
            case "/help", "/", "" -> new Response(200, Map.of(
                "content-type", "application/json; charset=utf-8",
                "cache-control", "public, max-age=3600"), HELP);
            default -> error(404, "not found: " + route);
        };
    }

    private static Response refusable(Supplier<Response> answer) {
        try {
            return answer.get();
        } catch (Refusal r) {
            return error(r.status, r.getMessage());
        }
    }

    private Response hit(Optional<Site> site, Map<String, String> headers, Map<String, String> query) {
        // Unknown origins (GitHub Pages previews, local files, other sites) and robots are not counted.
        if (site.isEmpty() || Visitor.isBot(headers.get("user-agent"))) {
            return new Response(204, Map.of("cache-control", "no-store"), "");
        }
        Site s = site.get();
        Visitor v = Visitor.of(headers, query.get("l"), query.get("v"), query.get("p"));
        store.increment(s.dayKey(s.today(clock.get())), v.sortKey(), v.lat(), v.lon());
        return new Response(204, Map.of("cache-control", "no-store"), "");
    }

    /** Always 204: a beacon that makes no sense, a robot or an unknown site is not counted. */
    private Response read(Optional<Site> site, Map<String, String> headers, Map<String, String> query) {
        Response done = new Response(204, Map.of("cache-control", "no-store"), "");
        if (site.isEmpty() || Visitor.isBot(headers.get("user-agent"))) {
            return done;
        }
        Site s = site.get();
        String key = s.readingKey(s.today(clock.get()));
        if (query.containsKey("g")) {
            String followed = Reading.linkKey(query.get("p"), query.get("l"), query.get("g"));
            if (followed != null) {
                store.add(key, followed, Map.of("n", 1L));
            }
            return done;
        }
        String item = Reading.sortKey(query.get("p"), query.get("l"), query.get("k"));
        Map<String, Long> numbers = Reading.numbers(query.get("t"), query.get("s"));
        if (item != null && !numbers.isEmpty()) {
            store.add(key, item, numbers);
        }
        return done;
    }

    /**
     * The reading times for everybody: an answer kept in the table. When it is older than the site's {@code refresh},
     * one request (whoever comes first) counts it anew; the others get the old one meanwhile.
     */
    private Response reading(Optional<Site> fromOrigin, String origin, Map<String, String> query) {
        known(query, STATS_PARAMS, "/reading");
        int days = readingDays(query.get("days"));
        Site s = site(fromOrigin, origin, query.get("site"));
        String sk = "reading|" + days;
        long now = clock.get().getEpochSecond();
        VisitsStore.Kept kept = store.kept(s.keptKey(), sk);
        boolean old = kept == null || now - kept.claimed() >= s.refresh();
        if (old && store.claim(s.keptKey(), sk, kept == null ? null : kept.claimed(), now)) {
            String body = Json.write(countReading(s, days, s.least()));
            store.keep(s.keptKey(), sk, body);
            return new Response(200, sharedJson(), body);
        }
        if (kept == null || kept.body() == null) {
            return error(503, "the reading times are being counted, try again in a minute");
        }
        return new Response(200, sharedJson(), kept.body());
    }

    /** The reading times as they are now, with every number: for the owner, called by the schedule, not by a request. */
    public String freshReading(String siteId, int days) {
        return Json.write(countReading(sites.byId(siteId).orElseThrow(), days, 1));
    }

    private Map<String, Object> countReading(Site s, int days, int least) {
        Instant now = clock.get();
        LocalDate today = s.today(now);
        Map<String, Object> body = head(s, today, days);
        body.put("counted", now.truncatedTo(ChronoUnit.SECONDS).toString());
        body.put("refresh", least == s.least() ? s.refresh() : null);
        body.put("least", least);
        body.put("pages", Reading.pages(SideBySide.read(lastDays(today, days), day -> readingOf(s, day, today)), least));
        return body;
    }

    /** The items of one day; those of finished days never change and are read once. */
    private List<VisitsStore.Numbers> readingOf(Site s, LocalDate day, LocalDate today) {
        String pk = s.readingKey(day);
        if (!day.isBefore(today.minusDays(1))) {
            return store.numbers(pk);
        }
        finished.keySet().removeIf(k -> finished.size() > MOST_FINISHED);
        return finished.computeIfAbsent(pk, store::numbers);
    }

    private static int readingDays(String value) {
        int days = days(value);
        if (!READING_DAYS.contains(days)) {
            throw new Refusal(400, "days must be 7, 30 or " + MAX_DAYS + ", got: " + value);
        }
        return days;
    }

    private Response totals(Optional<Site> fromOrigin, String origin, Map<String, String> query) {
        known(query, TOTALS_PARAMS, "/totals");
        Site s = site(fromOrigin, origin, query.get("site"));
        LocalDate today = s.today(clock.get());
        TreeMap<LocalDate, Long> perDay = Totals.perDay(store, s, today);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("site", s.id());
        body.put("zone", s.zone().getId());
        body.put("today", today.toString());
        body.put("since", perDay.entrySet().stream().filter(e -> e.getValue() > 0).findFirst().map(e -> e.getKey().toString()).orElse(null));
        Map<String, Object> views = new LinkedHashMap<>();
        views.put("today", perDay.get(today));
        views.put("days7", Totals.last(perDay, today, 7));
        views.put("days30", Totals.last(perDay, today, 30));
        views.put("all", Totals.sum(perDay));
        body.put("views", views);
        return json(200, body, SHARED);
    }

    private Response summary(Optional<Site> fromOrigin, String origin, Map<String, String> query) {
        known(query, SUMMARY_PARAMS, "/summary");
        int days = days(query.get("days"));
        Site s = site(fromOrigin, origin, query.get("site"));
        LocalDate today = s.today(clock.get());
        String page = query.get("page") == null ? null : Visitor.page(query.get("page"));
        Summary summary = new Summary(page);
        List<LocalDate> period = lastDays(today, days);
        List<List<VisitsStore.Row>> perDay = SideBySide.read(period, day -> store.rows(s.dayKey(day)));
        for (int i = period.size() - 1; i >= 0; i--) {
            summary.add(period.get(i), perDay.get(i));
        }
        Map<String, Object> body = head(s, today, days);
        body.put("only", page);
        summary.writeTo(body);
        return json(200, body, SHARED);
    }

    private Response stats(Optional<Site> fromOrigin, String origin, Map<String, String> query) {
        known(query, STATS_PARAMS, "/stats");
        int days = days(query.get("days"));
        Site s = site(fromOrigin, origin, query.get("site"));
        LocalDate today = s.today(clock.get());

        List<Map<String, Object>> rows = new ArrayList<>();
        SideBySide.read(lastDays(today, days), day -> rows(s, day)).forEach(rows::addAll);

        Map<String, Object> body = head(s, today, days);
        if (rows.size() > MAX_ROWS) {
            body.put("all_rows", rows.size());   // the newest days are kept; /summary has the sums of all
        }
        body.put("rows", rows.size() > MAX_ROWS ? rows.subList(0, MAX_ROWS) : rows);
        return json(200, body, SHARED);
    }

    /** Today and the days before it, the newest first. */
    private static List<LocalDate> lastDays(LocalDate today, int days) {
        return IntStream.range(0, days).mapToObj(today::minusDays).toList();
    }

    private static Map<String, Object> head(Site s, LocalDate today, int days) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("site", s.id());
        body.put("zone", s.zone().getId());
        body.put("today", today.toString());
        body.put("days", days);
        return body;
    }

    private static void known(Map<String, String> query, Set<String> params, String path) {
        List<String> unknown = query.keySet().stream().filter(k -> !params.contains(k)).sorted().toList();
        if (!unknown.isEmpty()) {
            throw new Refusal(400, "unknown parameter(s): " + String.join(", ", unknown) + " (" + path + " takes "
                + String.join(", ", params.stream().sorted().toList()) + ")");
        }
    }

    private List<Map<String, Object>> rows(Site site, LocalDate day) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (VisitsStore.Row r : store.rows(site.dayKey(day))) {
            String[] p = Visitor.parts(r.sortKey());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("day", day.toString());
            row.put("country", p[0]);
            row.put("region", p[1]);
            row.put("city", p[2]);
            row.put("device", p[3]);
            row.put("os", p[4]);
            row.put("browser", p[5]);
            row.put("lang", p[6]);
            row.put("version", p[7]);
            row.put("page", p[8]);
            row.put("n", r.n());
            row.put("lat", r.lat());
            row.put("lon", r.lon());
            out.add(row);
        }
        return out;
    }

    /** The {@code days} parameter: absent means {@value #DEFAULT_DAYS}, anything else must be 1–{@value #MAX_DAYS}. */
    static int days(String value) {
        if (value == null) {
            return DEFAULT_DAYS;
        }
        try {
            int days = Integer.parseInt(value.strip());
            if (days >= 1 && days <= MAX_DAYS) {
                return days;
            }
        } catch (NumberFormatException e) {
            // refused below
        }
        throw new Refusal(400, "days must be a whole number from 1 to " + MAX_DAYS + ", got: " + value);
    }

    /** The site of a registered Origin; {@code ?site=} only for reading without one (or naming the same site). */
    private Site site(Optional<Site> fromOrigin, String origin, String id) {
        if (fromOrigin.isPresent()) {
            if (id != null && !id.equals(fromOrigin.get().id())) {
                throw new Refusal(400, "site=" + id + " does not match the Origin " + origin.strip());
            }
            return fromOrigin.get();
        }
        if (id != null) {
            return sites.byId(id).orElseThrow(() -> new Refusal(404, "unknown site: " + id));
        }
        if (origin != null && !origin.isBlank()) {
            throw new Refusal(404, "origin not registered: " + origin.strip());
        }
        throw new Refusal(400, "which site? add ?site=SITE_ID (or call from a registered site's page)");
    }

    /** Lets the browser read the answer, but only on the registered origin it came from. */
    private static Response cors(Optional<Site> site, String origin, Response r) {
        Map<String, String> headers = new LinkedHashMap<>(r.headers());
        headers.put("vary", "Origin");
        site.ifPresent(s -> headers.put("access-control-allow-origin", origin.strip()));
        return new Response(r.status(), headers, r.body());
    }

    private static Map<String, String> preflightHeaders() {
        return Map.of(
            "access-control-allow-methods", ALLOWED_METHODS,
            "access-control-max-age", "86400",
            "cache-control", "no-store");
    }

    private static Response error(int status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        body.put("help", "/help");
        return json(status, body, "no-store");
    }

    /** The answer of {@code /help}: what each path takes and answers. */
    private static Map<String, Object> help() {
        Map<String, Object> help = new LinkedHashMap<>();
        help.put("service", "ai-sites-visits: privacy-friendly page-view counts for static sites (no cookies, no IP addresses)");
        help.put("source", "https://github.com/krm-demo/ai-sites-visits");
        help.put("paths", List.of(
            path("/visits.js", Map.of(),
                "the beacon: <script src=\"https://visits.krm-demo.org/visits.js\" async></script>"),
            path("/hit", Map.of("l", "page language", "v", "site version", "p", "page path"),
                "counts one page view for the site of the Origin header; always 204"),
            path("/stats", Map.of(
                    "days", "1-" + MAX_DAYS + ", default " + DEFAULT_DAYS,
                    "site", "site id, only without a registered Origin (reading by hand)"),
                "{site, zone, today, days, rows:[{day, country, region, city, device, os, browser, lang, version, page, n, lat, lon}]}"),
            path("/totals", Map.of("site", "as for /stats"),
                "{site, zone, today, since, views:{today, days7, days30, all}}: page views, ready for a line on every page"),
            path("/summary", Map.of(
                    "days", "1-" + MAX_DAYS + ", default " + DEFAULT_DAYS,
                    "page", "count only this page; the list of pages stays whole",
                    "site", "as for /stats"),
                "{site, zone, today, days, only, total, by_day, pages, countries, cities, page:[[path, n]], country, "
                    + "city:[{city, region, country, n, lat, lon}], device, os, browser, lang, version}"),
            path("/reading.js", Map.of(),
                "measures how long each section of the page is on the screen, no cookies: "
                    + "<script src=\"https://visits.krm-demo.org/reading.js\" async></script>"),
            path("/read", Map.of("p", "page path", "l", "page language", "k", "key of the list of sections",
                    "t", "seconds of the page, 0::95", "s", "seconds of the sections, 0::12,3::40",
                    "g", "a link followed, instead of k, t and s"),
                "adds to the sums of the page; always 204"),
            path("/reading", Map.of("days", "7, 30 or " + MAX_DAYS + ", default " + DEFAULT_DAYS, "site", "as for /stats"),
                "{site, zone, today, days, counted, refresh, least, pages:[{page, lang, key, opens, median, "
                    + "sections:[{i, reached, median}], links:[[target, n]]}]}; counted anew every refresh seconds at most; "
                    + "null instead of a number with fewer than least readers"),
            path("/health", Map.of(), "ok"),
            path("/help", Map.of(), "this answer")));
        help.put("prefix", "every path also works under /api");
        Map<String, Object> errors = new LinkedHashMap<>();
        errors.put("format", "{\"error\":\"MESSAGE\",\"help\":\"/help\"}");
        errors.put("400", "/stats: days not 1-" + MAX_DAYS + ", an unknown parameter, no site, or a site other than the Origin's");
        errors.put("403", "a method other than GET, HEAD, OPTIONS: refused by CloudFront (HTML page, not JSON)");
        errors.put("404", "unknown path; /stats for an unknown site or an unregistered Origin");
        errors.put("500", "failure inside (e.g. DynamoDB); details only in the log");
        errors.put("/hit, /read", "always 204, whatever their parameters");
        help.put("errors", errors);
        return help;
    }

    private static Map<String, Object> path(String path, Map<String, String> params, String answer) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("path", "GET " + path);
        p.put("params", new TreeMap<>(params));
        p.put("answer", answer);
        return p;
    }

    private static Response script(String body) {
        return new Response(200, Map.of(
            "content-type", "text/javascript; charset=utf-8",
            "cache-control", "public, max-age=3600"), body);
    }

    private static Map<String, String> sharedJson() {
        return Map.of("content-type", "application/json; charset=utf-8", "cache-control", SHARED);
    }

    private static Response json(int status, Object body, String cache) {
        return new Response(status, Map.of(
            "content-type", "application/json; charset=utf-8",
            "cache-control", cache), Json.write(body));
    }

    private static String resource(String name) {
        try (InputStream in = VisitsApi.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
