package com.gs8.navtbox;

/** Решение «подтянуть нашу дистанцию вниз к Yango» в ближнем режиме. Чистая логика, без Android (тестируется в CI). */
public final class NearSnap {
    private NearSnap() {}

    /** Стоим: Yango выровнялся по GPS, берём малую разницу. */
    public static final float GAP_STOPPED_M = 3f;
    /** Едем, режим по умолчанию (как в 3.24): запас на округление Yango. */
    public static final float GAP_MOVING_M = 8f;
    /** Едем, режим «и на ходу» (x_snapmove): тот же малый порог, что на стоянке. */
    public static final float GAP_MOVING_FULL_M = 3f;
    public static final long HOLD_MS = 700;
    public static final long HOLD_MOVING_FULL_MS = 500;

    public static boolean stopped(float speedMs) { return speedMs >= 0f && speedMs < 0.3f; }

    /** Нужная разница нашей оценки над Yango (м). */
    public static float gapNeeded(boolean stopped, boolean moveFull) {
        return stopped ? GAP_STOPPED_M : (moveFull ? GAP_MOVING_FULL_M : GAP_MOVING_M);
    }

    public static long holdMs(boolean stopped, boolean moveFull) {
        return (!stopped && moveFull) ? HOLD_MOVING_FULL_MS : HOLD_MS;
    }

    /**
     * Yango строго ниже нашей оценки на нужную разницу и не ноль (srcD>=5): кандидат на подтяжку.
     * Если наша оценка меньше либо равна Yango — никогда (счётчик вверх не растёт).
     */
    public static boolean candidate(float est, int srcD, float speedMs, boolean moveFull) {
        if (srcD < 5) return false;
        return est - srcD >= gapNeeded(stopped(speedMs), moveFull);
    }
}
