package org.krmdemo.sitesvisits;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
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
 *   <li>{@code GET /read?p=<path>&l=<lang>&k=<key>&t=<time>&s=<sections>} — how long the sections of a page were on the
 *       screen; the site is that of the {@code Origin}. Answers 204.</li>
 *   <li>{@code GET /visits.js}, {@code GET /reading.js} — the beacon scripts, a line each to include.</li>
 *   <li>{@code GET /health} — "ok".</li>
 *   <li>{@code GET /help} (also {@code /}) — this list as JSON.</li>
 * </ul>
 * Readers get the numbers as ready files, which {@link #ready} counts on a schedule; no request counts them.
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
    /** The periods of the ready files, days. */
    static final List<Integer> PERIODS = List.of(7, 30, MAX_DAYS);
    /** {@code /stats} is the same for everybody: CloudFront keeps it for an hour. */
    static final String SHARED = "public, max-age=600, s-maxage=3600";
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
    /** Finished days never change: those already read, by partition key. */
    private final Map<String, List<VisitsStore.Numbers>> finishedReading = new ConcurrentHashMap<>();
    private final Map<String, List<VisitsStore.Row>> finishedRows = new ConcurrentHashMap<>();
    static final int MOST_FINISHED = 600;
    static final int MOST_ROWS_REMEMBERED = 2_000;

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
            case "/read" -> cors(fromOrigin, origin, read(fromOrigin, headers, query));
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
        Response done = new Response(204, Map.of("cache-control", "no-store"), "");
        if (site.isEmpty()) {   // local files, other sites
            return done;
        }
        Site s = site.get();
        LocalDate day = s.today(clock.get());
        boolean robot = Visitor.isBot(headers.get("user-agent"));
        if (robot || People.isProgram(headers)) {   // counted apart: not a view of a reader
            store.add(s.programsKey(), day.toString(), Map.of(robot ? "robots" : "programs", 1L));
            return done;
        }
        Visitor v = Visitor.of(headers, query.get("l"), query.get("v"), query.get("p"));
        store.increment(s.dayKey(day), v.sortKey(), v.lat(), v.lon());
        person(s, day.toString(), headers);
        return done;
    }

    private record DayRandom(String day, String random) {
    }

    private final Map<String, DayRandom> randoms = new ConcurrentHashMap<>();
    /** The marks of the day known here, by site and day: most visits add nothing to them and need no write. */
    private final Map<String, long[]> marks = new ConcurrentHashMap<>();

    private void person(Site s, String day, Map<String, String> headers) {
        DayRandom random = randoms.get(s.id());
        if (random == null || !random.day().equals(day)) {
            byte[] fresh = new byte[16];
            new SecureRandom().nextBytes(fresh);
            random = new DayRandom(day, store.random(s.randomKey(), day, HexFormat.of().formatHex(fresh)));
            randoms.put(s.id(), random);
            marks.keySet().removeIf(key -> key.startsWith(s.id() + "#"));
        }
        People.Mark mark = People.mark(random.random(), headers);
        if (mark == null) {
            return;
        }
        long[] known = marks.computeIfAbsent(s.dayKey(LocalDate.parse(day)), key -> new long[People.REGISTERS]);
        if (known[mark.register()] < mark.zeros()) {
            store.raise(s.peopleKey(), day, People.register(mark.register()), mark.zeros());
            known[mark.register()] = mark.zeros();
        }
    }

    /** Different visitors per day; days before this was counted are missing. */
    private TreeMap<LocalDate, Long> people(Site s) {
        TreeMap<LocalDate, Long> perDay = new TreeMap<>();
        store.numbers(s.peopleKey()).forEach(day -> perDay.put(LocalDate.parse(day.sortKey()), People.estimate(day.values())));
        return perDay;
    }

    private static long last(TreeMap<LocalDate, Long> perDay, LocalDate today, int days) {
        return Totals.sum(perDay.tailMap(today.minusDays(days - 1L), true));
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

    /** The ids of all registered sites. */
    public List<String> siteIds() {
        return sites.ids();
    }

    /**
     * The numbers of a site as files for its readers, by name. Called by the schedule of infra/visits-api.yaml, never by a
     * request, so readers and robots cannot make the service count anything.
     * <ul>
     *   <li>{@code totals.json}: page views today, in 7 and 30 days and of all time, and different visitors a day
     *       ({@link People}) added up, for a line on every page;</li>
     *   <li>{@code summary-<days>.json}: page views per day, page, place, device and so on; different visitors per day; views
     *       that were left out because a robot or a program on a rented computer opened the page;</li>
     *   <li>{@code pages-<days>.json}: the same for every page apart;</li>
     *   <li>{@code reading-<days>.json}: reading times per page and section.</li>
     * </ul>
     */
    public Map<String, String> ready(String siteId) {
        Site s = sites.byId(siteId).orElseThrow();
        return files(s, s.least(), true);
    }

    private Map<String, String> files(Site s, int least, boolean pagesApart) {
        Instant now = clock.get();
        LocalDate today = s.today(now);
        Map<String, String> files = new LinkedHashMap<>();
        TreeMap<LocalDate, Long> people = people(s);
        files.put("totals.json", Json.write(totals(s, now, people)));
        List<VisitsStore.Numbers> programs = store.numbers(s.programsKey());
        List<LocalDate> all = lastDays(today, MAX_DAYS);
        List<List<VisitsStore.Row>> rows = SideBySide.read(all, day -> rowsOf(s, day, today));
        for (int days : PERIODS) {
            Map<String, Object> body = head(s, now, days);
            Summary summary = new Summary(Summary.MOST);
            Map<String, Summary> perPage = new TreeMap<>();
            for (int i = days - 1; i >= 0; i--) {
                summary.add(all.get(i), rows.get(i));
            }
            summary.writeTo(body);
            LocalDate first = today.minusDays(days - 1L);
            Map<String, Object> visitors = new LinkedHashMap<>();
            visitors.put("total", last(people, today, days));
            visitors.put("since", people.isEmpty() ? null : people.firstKey().toString());
            Map<String, Long> perDay = new LinkedHashMap<>();
            people.tailMap(first, true).forEach((day, n) -> perDay.put(day.toString(), n));
            visitors.put("by_day", perDay);
            body.put("visitors", visitors);
            for (String name : List.of("robots", "programs")) {
                body.put(name, programs.stream().filter(day -> day.sortKey().compareTo(first.toString()) >= 0)
                    .mapToLong(day -> day.values().getOrDefault(name, 0L)).sum());
            }
            files.put("summary-" + days + ".json", Json.write(body));

            if (!pagesApart) {
                continue;
            }
            Set<String> pages = summary.mostRead(Summary.MOST_PAGES_APART);
            for (int i = days - 1; i >= 0; i--) {
                Map<String, List<VisitsStore.Row>> byPage = new HashMap<>();
                for (VisitsStore.Row row : rows.get(i)) {
                    byPage.computeIfAbsent(Visitor.parts(row.sortKey())[8], k -> new ArrayList<>()).add(row);
                }
                for (String page : pages) {
                    perPage.computeIfAbsent(page, k -> new Summary(Summary.MOST_OF_A_PAGE))
                        .add(all.get(i), byPage.getOrDefault(page, List.of()));
                }
            }
            Map<String, Object> apart = new LinkedHashMap<>();
            perPage.forEach((page, one) -> {
                Map<String, Object> numbers = new LinkedHashMap<>();
                one.writeTo(numbers);
                numbers.remove("page");
                numbers.remove("pages");
                apart.put(page, numbers);
            });
            body = head(s, now, days);
            body.put("apart", apart);
            files.put("pages-" + days + ".json", Json.write(body));
        }
        reading(s, now, least).forEach((name, body) -> files.put(name, Json.write(body)));
        return files;
    }

    /**
     * The numbers of this moment for the owner, by the schedule: the files of {@link #ready} without {@code pages-<days>.json}, and
     * the reading times with nothing left out.
     */
    public Map<String, String> fresh(String siteId) {
        return files(sites.byId(siteId).orElseThrow(), 1, false);
    }

    private Map<String, Map<String, Object>> reading(Site s, Instant now, int least) {
        LocalDate today = s.today(now);
        List<List<VisitsStore.Numbers>> all = SideBySide.read(lastDays(today, MAX_DAYS), day -> readingOf(s, day, today));
        Map<String, Map<String, Object>> files = new LinkedHashMap<>();
        for (int days : PERIODS) {
            Map<String, Object> body = head(s, now, days);
            body.put("least", least);
            body.put("pages", Reading.pages(all.subList(0, days), least));
            files.put("reading-" + days + ".json", body);
        }
        return files;
    }

    private Map<String, Object> totals(Site s, Instant now, TreeMap<LocalDate, Long> people) {
        LocalDate today = s.today(now);
        TreeMap<LocalDate, Long> perDay = Totals.perDay(store, s, today);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("site", s.id());
        body.put("zone", s.zone().getId());
        body.put("today", today.toString());
        body.put("counted", now.truncatedTo(ChronoUnit.SECONDS).toString());
        body.put("since", perDay.entrySet().stream().filter(e -> e.getValue() > 0).findFirst().map(e -> e.getKey().toString()).orElse(null));
        Map<String, Object> views = new LinkedHashMap<>();
        views.put("today", perDay.get(today));
        views.put("days7", Totals.last(perDay, today, 7));
        views.put("days30", Totals.last(perDay, today, 30));
        views.put("all", Totals.sum(perDay));
        body.put("views", views);
        Map<String, Object> visitors = new LinkedHashMap<>();
        visitors.put("today", last(people, today, 1));
        visitors.put("days7", last(people, today, 7));
        visitors.put("days30", last(people, today, 30));
        visitors.put("since", people.isEmpty() ? null : people.firstKey().toString());
        body.put("visitors", visitors);
        return body;
    }

    private List<VisitsStore.Numbers> readingOf(Site s, LocalDate day, LocalDate today) {
        String pk = s.readingKey(day);
        if (!day.isBefore(today.minusDays(1))) {
            return store.numbers(pk);
        }
        if (finishedReading.size() > MOST_FINISHED) {
            finishedReading.clear();
        }
        return finishedReading.computeIfAbsent(pk, store::numbers);
    }

    private List<VisitsStore.Row> rowsOf(Site s, LocalDate day, LocalDate today) {
        String pk = s.dayKey(day);
        List<VisitsStore.Row> known = finishedRows.get(pk);
        if (known != null) {
            return known;
        }
        List<VisitsStore.Row> rows = store.rows(pk);
        if (day.isBefore(today.minusDays(1)) && rows.size() <= MOST_ROWS_REMEMBERED) {
            if (finishedRows.size() > MOST_FINISHED) {
                finishedRows.clear();
            }
            finishedRows.put(pk, rows);
        }
        return rows;
    }

    private Response stats(Optional<Site> fromOrigin, String origin, Map<String, String> query) {
        known(query, STATS_PARAMS, "/stats");
        int days = days(query.get("days"));
        Site s = site(fromOrigin, origin, query.get("site"));
        LocalDate today = s.today(clock.get());

        List<Map<String, Object>> rows = new ArrayList<>();
        SideBySide.read(lastDays(today, days), day -> rows(s, day)).forEach(rows::addAll);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("site", s.id());
        body.put("zone", s.zone().getId());
        body.put("today", today.toString());
        body.put("days", days);
        if (rows.size() > MAX_ROWS) {
            body.put("all_rows", rows.size());   // the newest days are kept; the ready files have the sums of all
        }
        body.put("rows", rows.size() > MAX_ROWS ? rows.subList(0, MAX_ROWS) : rows);
        return json(200, body, SHARED);
    }

    /** Today and the days before it, the newest first. */
    private static List<LocalDate> lastDays(LocalDate today, int days) {
        return IntStream.range(0, days).mapToObj(today::minusDays).toList();
    }

    private static Map<String, Object> head(Site s, Instant now, int days) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("site", s.id());
        body.put("zone", s.zone().getId());
        body.put("today", s.today(now).toString());
        body.put("counted", now.truncatedTo(ChronoUnit.SECONDS).toString());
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
            path("/reading.js", Map.of(),
                "measures how long each section of the page is on the screen, no cookies: "
                    + "<script src=\"https://visits.krm-demo.org/reading.js\" async></script>"),
            path("/read", Map.of("p", "page path", "l", "page language", "k", "key of the list of sections",
                    "t", "seconds of the page, 0::95", "s", "seconds of the sections, 0::12,3::40",
                    "g", "a link followed, instead of k, t and s"),
                "adds to the sums of the page; always 204"),
            path("/ready/SITE_ID/totals.json", Map.of(),
                "{site, zone, today, counted, since, views:{today, days7, days30, all}}: page views, for a line on every page"),
            path("/ready/SITE_ID/summary-DAYS.json", Map.of("DAYS", "7, 30 or " + MAX_DAYS),
                "{site, zone, today, counted, days, total, by_day, pages, countries, cities, page:[[path, n]], country, "
                    + "city:[{city, region, country, n, lat, lon}], device, os, browser, lang, version}"),
            path("/ready/SITE_ID/pages-DAYS.json", Map.of("DAYS", "7, 30 or " + MAX_DAYS),
                "{..., apart:{path: the numbers of summary-DAYS.json, of this page only}}"),
            path("/ready/SITE_ID/reading-DAYS.json", Map.of("DAYS", "7, 30 or " + MAX_DAYS),
                "{..., least, pages:[{page, lang, key, opens, median, sections:[{i, reached, median}], links:[[target, n]]}]}; "
                    + "null instead of a number with fewer than least readers"),
            path("/health", Map.of(), "ok"),
            path("/help", Map.of(), "this answer")));
        help.put("ready", "the files under /ready are counted once an hour, \"counted\" says when");
        help.put("prefix", "every path but /ready also works under /api");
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
