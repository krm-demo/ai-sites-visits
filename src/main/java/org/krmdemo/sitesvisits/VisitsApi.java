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
 * </ul>
 * The same paths also work with an {@code /api} prefix.
 */
public final class VisitsApi {

    /** An HTTP answer. */
    public record Response(int status, Map<String, String> headers, String body) {
    }

    static final int MAX_DAYS = 92;
    static final int DEFAULT_DAYS = 30;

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
        String route = path == null ? "" : path.replaceFirst("^/api(?=/)", "");
        String origin = headers.get("origin");
        Optional<Site> fromOrigin = sites.byOrigin(origin);
        if ("OPTIONS".equalsIgnoreCase(method)) {
            return cors(fromOrigin, origin, new Response(204, preflightHeaders(), ""));
        }
        if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) {
            return json(405, Map.of("error", "method not allowed"), "no-store");
        }
        return switch (route) {
            case "/hit" -> cors(fromOrigin, origin, hit(fromOrigin, headers, query));
            case "/stats" -> cors(fromOrigin, origin, stats(fromOrigin.or(() -> sites.byId(query.get("site"))), query));
            case "/visits.js" -> new Response(200, Map.of(
                "content-type", "text/javascript; charset=utf-8",
                "cache-control", "public, max-age=3600"), beacon);
            case "/health" -> new Response(200, Map.of("content-type", "text/plain", "cache-control", "no-store"), "ok");
            default -> json(404, Map.of("error", "not found"), "no-store");
        };
    }

    private Response hit(Optional<Site> site, Map<String, String> headers, Map<String, String> query) {
        // Unknown origins (GitHub Pages previews, local files, other sites) and robots are not counted.
        if (site.isEmpty() || Visitor.isBot(headers.get("user-agent"))) {
            return new Response(204, Map.of("cache-control", "no-store"), "");
        }
        Site s = site.get();
        Visitor v = Visitor.of(headers, query.get("l"), query.get("v"));
        store.increment(s.dayKey(s.today(clock.get())), v.sortKey(), v.lat(), v.lon());
        return new Response(204, Map.of("cache-control", "no-store"), "");
    }

    private Response stats(Optional<Site> site, Map<String, String> query) {
        if (site.isEmpty()) {
            return json(404, Map.of("error", "unknown site"), "no-store");
        }
        Site s = site.get();
        int days = days(query.get("days"));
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
            return json(503, Map.of("error", "interrupted"), "no-store");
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
            row.put("n", r.n());
            row.put("lat", r.lat());
            row.put("lon", r.lon());
            out.add(row);
        }
        return out;
    }

    static int days(String value) {
        try {
            return Math.max(1, Math.min(Integer.parseInt(value.strip()), MAX_DAYS));
        } catch (NullPointerException | NumberFormatException e) {
            return DEFAULT_DAYS;
        }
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
            "access-control-allow-methods", "GET, HEAD, OPTIONS",
            "access-control-max-age", "86400",
            "cache-control", "no-store");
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
