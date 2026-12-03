package org.krmdemo.sitesvisits;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

/**
 * The visits API, independent of AWS Lambda (so it can be tested without it).
 *
 * <ul>
 *   <li>{@code GET /hit?l=<lang>&v=<version>&p=<path>} — one page view; the site is taken from the {@code Origin} header,
 *       never from the query, so no page can write into another site's numbers. Answers 204.</li>
 *   <li>{@code GET /stats?days=N} (1–92) — daily rows of the site of the {@code Origin} header
 *       (or of {@code ?site=<id>} when there is no Origin, for reading by hand).</li>
 *   <li>{@code GET /visits.js} — the beacon script a site includes with one line.</li>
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
    static final Set<String> STATS_PARAMS = Set.of("days", "site");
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

    public VisitsApi(VisitsStore store, Supplier<Instant> clock) {
        this.store = store;
        this.clock = clock;
        this.sites = new SiteRegistry(store, clock);
        this.beacon = resource("/visits.js");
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
            case "/visits.js" -> new Response(200, Map.of(
                "content-type", "text/javascript; charset=utf-8",
                "cache-control", "public, max-age=3600"), beacon);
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

    private Response stats(Optional<Site> fromOrigin, String origin, Map<String, String> query) {
        List<String> unknown = query.keySet().stream().filter(k -> !STATS_PARAMS.contains(k)).sorted().toList();
        if (!unknown.isEmpty()) {
            throw new Refusal(400, "unknown parameter(s): " + String.join(", ", unknown) + " (/stats takes days, site)");
        }
        int days = days(query.get("days"));
        Site s = site(fromOrigin, origin, query.get("site"));
        LocalDate today = s.today(clock.get());

        // One query per day, run side by side on virtual threads: 92 days take about as long as one.
        List<List<Map<String, Object>>> perDay = new ArrayList<>(days);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<List<Map<String, Object>>>> futures = new ArrayList<>(days);
            for (int i = 0; i < days; i++) {
                LocalDate day = today.minusDays(i);
                futures.add(pool.submit(() -> rows(s, day)));
            }
            for (Future<List<Map<String, Object>>> f : futures) {
                perDay.add(f.get());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return error(503, "interrupted");
        } catch (ExecutionException e) {
            throw new IllegalStateException("reading the counters failed", e.getCause());
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        perDay.forEach(rows::addAll);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("site", s.id());
        body.put("zone", s.zone().getId());
        body.put("today", today.toString());
        body.put("days", days);
        body.put("rows", rows);
        return json(200, body, "public, max-age=120");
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
                "the beacon: <script src=\"https://visits.krm-demo.org/visits.js\" defer></script>"),
            path("/hit", Map.of("l", "page language", "v", "site version", "p", "page path"),
                "counts one page view for the site of the Origin header; always 204"),
            path("/stats", Map.of(
                    "days", "1-" + MAX_DAYS + ", default " + DEFAULT_DAYS,
                    "site", "site id, only without a registered Origin (reading by hand)"),
                "{site, zone, today, days, rows:[{day, country, region, city, device, os, browser, lang, version, page, n, lat, lon}]}"),
            path("/health", Map.of(), "ok"),
            path("/help", Map.of(), "this answer")));
        help.put("prefix", "every path also works under /api");
        Map<String, Object> errors = new LinkedHashMap<>();
        errors.put("format", "{\"error\":\"MESSAGE\",\"help\":\"/help\"}");
        errors.put("400", "/stats: days not 1-" + MAX_DAYS + ", an unknown parameter, no site, or a site other than the Origin's");
        errors.put("403", "a method other than GET, HEAD, OPTIONS: refused by CloudFront (HTML page, not JSON)");
        errors.put("404", "unknown path; /stats for an unknown site or an unregistered Origin");
        errors.put("500", "failure inside (e.g. DynamoDB); details only in the log");
        errors.put("/hit", "always 204, whatever its parameters");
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
