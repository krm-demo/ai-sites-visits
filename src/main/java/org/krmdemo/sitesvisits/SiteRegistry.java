package org.krmdemo.sitesvisits;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The registered sites, read from the table and kept in memory for a few minutes,
 * so a new site starts counting without a redeploy.
 */
public final class SiteRegistry {

    static final Duration TTL = Duration.ofMinutes(5);

    private final VisitsStore store;
    private final Supplier<Instant> clock;

    private volatile Snapshot snapshot;

    private record Snapshot(Instant loaded, Map<String, Site> byId, Map<String, Site> byOrigin) {
    }

    public SiteRegistry(VisitsStore store, Supplier<Instant> clock) {
        this.store = store;
        this.clock = clock;
    }

    /** The site whose pages are served from this browser origin ({@code https://krm-demo.org}). */
    public Optional<Site> byOrigin(String origin) {
        if (origin == null || origin.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(current().byOrigin().get(normalize(origin)));
    }

    /** The site with this id ({@code krm-demo.org}). */
    public Optional<Site> byId(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(current().byId().get(id.strip().toLowerCase(Locale.ROOT)));
    }

    /** The ids of all sites, in alphabetical order. */
    public List<String> ids() {
        return current().byId().values().stream().map(Site::id).sorted().toList();
    }

    /** Forgets the cached registry (the next call reads the table again). */
    public void refresh() {
        snapshot = null;
    }

    private Snapshot current() {
        Instant now = clock.get();
        Snapshot s = snapshot;
        if (s == null || now.isAfter(s.loaded().plus(TTL))) {
            s = load(now);
            snapshot = s;
        }
        return s;
    }

    private Snapshot load(Instant now) {
        List<Site> sites = store.sites();
        Map<String, Site> byId = new HashMap<>();
        Map<String, Site> byOrigin = new HashMap<>();
        for (Site site : sites) {
            byId.put(site.id().toLowerCase(Locale.ROOT), site);
            for (String origin : site.origins()) {
                byOrigin.put(normalize(origin), site);
            }
        }
        return new Snapshot(now, Map.copyOf(byId), Map.copyOf(byOrigin));
    }

    /** {@code HTTPS://Krm-Demo.org/} and {@code https://krm-demo.org} are the same origin. */
    static String normalize(String origin) {
        String o = origin.strip().toLowerCase(Locale.ROOT);
        while (o.endsWith("/")) {
            o = o.substring(0, o.length() - 1);
        }
        return o;
    }
}
