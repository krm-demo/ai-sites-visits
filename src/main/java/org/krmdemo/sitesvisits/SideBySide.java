package org.krmdemo.sitesvisits;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;

/**
 * Reads many partitions of the table side by side, a few at a time.
 *
 * <p>The JDK keeps five idle connections per host. With five readers every query after the first five reuses an open
 * connection; more readers would open (and encrypt) a new connection for almost every query, which costs far more time
 * than the query itself.
 */
final class SideBySide {

    static final int READERS = 5;

    private SideBySide() {
    }

    /** {@code read} of every key, in the order of the keys. */
    static <K, V> List<V> read(List<K> keys, Function<K, V> read) {
        if (keys.size() < 2) {
            return keys.stream().map(read).toList();
        }
        try (ExecutorService pool = Executors.newFixedThreadPool(Math.min(READERS, keys.size()))) {
            List<Future<V>> futures = new ArrayList<>(keys.size());
            for (K key : keys) {
                futures.add(pool.submit(() -> read.apply(key)));
            }
            List<V> out = new ArrayList<>(keys.size());
            for (Future<V> f : futures) {
                out.add(f.get());
            }
            return out;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("reading the counters failed", e.getCause());
        }
    }
}
