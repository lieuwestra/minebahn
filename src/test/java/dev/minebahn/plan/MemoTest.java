package dev.minebahn.plan;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MemoTest {

    @Test
    void neverHoldsManyMoreValuesThanItsLimit() {
        Memo<Integer, Integer> memo = new Memo<>(100, k -> 2 * k);
        for (int i = 0; i < 10_000; i++) {
            assertEquals(2 * i, memo.get(i));
            assertTrue(memo.size() <= 202, "holds " + memo.size());
        }
    }

    @Test
    void valuesInUseAreKept() {
        AtomicInteger computed = new AtomicInteger();
        Memo<Integer, Integer> memo = new Memo<>(100, k -> {
            if (k == -1) computed.incrementAndGet();
            return k;
        });
        for (int i = 0; i < 5_000; i++) {
            memo.get(-1);
            memo.get(i);
        }
        assertEquals(1, computed.get());
    }

    @Test
    void severalThreadsShareOneComputation() {
        AtomicInteger computed = new AtomicInteger();
        Memo<Integer, Integer> memo = new Memo<>(1_000, k -> {
            computed.incrementAndGet();
            return k;
        });
        IntStream.range(0, 50_000).parallel().forEach(i -> assertEquals(i % 500, memo.get(i % 500)));
        assertEquals(500, computed.get());
    }

    @Test
    void answersStayRightWhileValuesAreForgotten() {
        // Every value needs the one before it, as roads need the road they fork from.
        class Chain {
            final Memo<Integer, Integer> memo = new Memo<>(20, k -> k % 50 == 0 ? k : this.memo.get(k - 1) + 1);
        }
        Chain chain = new Chain();
        IntStream.range(0, 100_000).parallel().forEach(i -> assertEquals(i % 3_000, chain.memo.get(i % 3_000)));
    }

    @Test
    void aFailureIsNotRemembered() {
        AtomicInteger tries = new AtomicInteger();
        Memo<Integer, Integer> memo = new Memo<>(10, k -> {
            if (tries.incrementAndGet() == 1) throw new IllegalStateException("first try");
            return k;
        });
        assertThrows(RuntimeException.class, () -> memo.get(7));
        assertEquals(7, memo.get(7));
    }
}
