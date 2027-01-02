package com.xlpvp.main;

/** Vertical motion from accepted COMBO hits on one player in one duel. */
final class ComboFlight {
    private static final int RESET_TICKS = 8;
    private static final int POSITION_GRACE_TICKS = 4;
    private static final double MAX_LIFT = 0.22;
    private static final double TARGET_HEIGHT = 1.15;
    // At three ticks between hits, +0.0784, 0 and -0.0784 balance out.
    private static final double HOLD_LIFT = 0.0784;
    private static final double HEIGHT_GAIN = 0.16;

    private long lastTick = -1;
    private double startY, height, velocity;

    double hit(long tick, double feetY) {
        long elapsed = tick - lastTick;
        if (lastTick < 0 || elapsed < 0 || elapsed >= RESET_TICKS) {
            // A new chain can start before the previous landing has reached the server.
            boolean landingPending = lastTick >= 0 && elapsed >= RESET_TICKS
                    && elapsed < RESET_TICKS + POSITION_GRACE_TICKS;
            startY = landingPending ? Math.min(startY, feetY) : feetY;
            height = 0;
        } else {
            advance(elapsed, Math.max(0, feetY - startY));
        }
        lastTick = tick;
        double lift = Math.clamp(HOLD_LIFT + HEIGHT_GAIN * (TARGET_HEIGHT - height), 0.04, MAX_LIFT);
        // Predict from the velocity the client actually receives in the motion packet.
        velocity = (int) (lift * 8000) / 8000.0;
        return lift;
    }

    private void advance(long ticks, double observedHeight) {
        double low = height, high = height;
        for (int i = 0; i < ticks; i++) {
            if (Math.abs(velocity) < 0.003) velocity = 0;
            height = Math.max(0, height + velocity);
            low = Math.min(low, height);
            high = Math.max(high, height);
            velocity = (velocity - 0.08) * 0.98;
        }
        // A delayed position can be anywhere on the previous arc. Allow another step
        // of slack and only correct drift outside it, never using the server's jump velocity.
        double nearest = Math.clamp(observedHeight, low - MAX_LIFT, high + MAX_LIFT);
        height = Math.max(0, height + (observedHeight - nearest));
    }
}
