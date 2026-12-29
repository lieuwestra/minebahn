package dev.villageroads.plan;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/** Computes each value once, also when several threads ask at the same time. Unlike computeIfAbsent, it may recurse. */
final class Memo<K, V> {
    private final ConcurrentHashMap<K, CompletableFuture<V>> values = new ConcurrentHashMap<>();
    private final Function<K, V> compute;

    Memo(Function<K, V> compute) {
        this.compute = compute;
    }

    V get(K key) {
        CompletableFuture<V> known = values.get(key);
        if (known == null) {
            CompletableFuture<V> mine = new CompletableFuture<>();
            known = values.putIfAbsent(key, mine);
            if (known == null) {
                try {
                    mine.complete(compute.apply(key));
                } catch (Throwable e) {
                    mine.completeExceptionally(e);
                    values.remove(key, mine);
                }
                known = mine;
            }
        }
        return known.join();
    }

    int size() {
        return values.size();
    }
}
