package dev.minebahn.plan;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Computes each value once, also when several threads ask at the same time. Unlike computeIfAbsent, it may recurse.
 * Values that were not used for a while are forgotten and computed again when needed, so compute must always give the same answer.
 */
public final class Memo<K, V> {

    /** Values move from old to young when they are used. When young is full it becomes old, and what was still old is dropped. */
    private record Generations<K, V>(ConcurrentHashMap<K, CompletableFuture<V>> young, ConcurrentHashMap<K, CompletableFuture<V>> old) {}

    private final int limit;
    private final Function<K, V> compute;
    private volatile Generations<K, V> current = new Generations<>(new ConcurrentHashMap<>(), new ConcurrentHashMap<>());

    /** @param limit how many of the last used values are certainly kept; at most about twice as many are in memory */
    public Memo(int limit, Function<K, V> compute) {
        this.limit = limit;
        this.compute = compute;
    }

    public V get(K key) {
        Generations<K, V> now = current;
        CompletableFuture<V> known = now.young.get(key);
        if (known != null && !known.isCompletedExceptionally()) {
            return known.join();
        }
        CompletableFuture<V> mine = new CompletableFuture<>();
        CompletableFuture<V> before = now.old.get(key);
        CompletableFuture<V> wanted = before != null && !before.isCompletedExceptionally() ? before : mine;
        known = now.young.compute(key, (k, v) -> v == null || v.isCompletedExceptionally() ? wanted : v);
        if (known == mine) {
            try {
                mine.complete(compute.apply(key));
            } catch (Throwable e) {
                mine.completeExceptionally(e); // the next one to ask tries again
            }
        }
        if (now.young.size() > limit) {
            forget(now);
        }
        return known.join();
    }

    private synchronized void forget(Generations<K, V> full) {
        if (current == full) {
            current = new Generations<>(new ConcurrentHashMap<>(), full.young);
        }
    }

    /** Whether the value is ready, or being computed. */
    boolean knows(K key) {
        Generations<K, V> now = current;
        return now.young.containsKey(key) || now.old.containsKey(key);
    }

    int size() {
        Generations<K, V> now = current;
        return now.young.size() + (int) now.old.keySet().stream().filter(k -> !now.young.containsKey(k)).count();
    }
}
