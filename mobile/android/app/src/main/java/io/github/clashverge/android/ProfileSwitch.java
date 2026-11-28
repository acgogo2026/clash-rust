package io.github.clashverge.android;

import java.util.concurrent.atomic.AtomicBoolean;

final class ProfileSwitch {
    interface Step { void run() throws Exception; }

    final String profileId;
    private final AtomicBoolean executed = new AtomicBoolean();
    private volatile boolean cancelled;

    ProfileSwitch(String profileId) {
        this.profileId = profileId;
    }

    void cancel() {
        cancelled = true;
    }

    boolean isCancelled() {
        return cancelled;
    }

    boolean execute(Step stop, Step activate, Step start) throws Exception {
        if (!executed.compareAndSet(false, true)) return false;
        if (cancelled) return false;
        stop.run();
        if (cancelled) return false;
        activate.run();
        if (cancelled) return false;
        start.run();
        return true;
    }
}
