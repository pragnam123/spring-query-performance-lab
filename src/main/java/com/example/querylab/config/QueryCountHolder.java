package com.example.querylab.config;

/**
 * Holds the per-request SQL statement count in a ThreadLocal.
 */
public final class QueryCountHolder {

    private static final ThreadLocal<Integer> QUERY_COUNT = ThreadLocal.withInitial(() -> 0);

    private QueryCountHolder() {
    }

    public static void reset() {
        QUERY_COUNT.set(0);
    }

    public static void increment() {
        QUERY_COUNT.set(QUERY_COUNT.get() + 1);
    }

    public static int get() {
        return QUERY_COUNT.get();
    }

    public static void clear() {
        QUERY_COUNT.remove();
    }
}
