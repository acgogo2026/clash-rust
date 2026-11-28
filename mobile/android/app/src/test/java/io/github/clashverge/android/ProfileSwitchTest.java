package io.github.clashverge.android;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class ProfileSwitchTest {
    @Test public void stopsTheOldCoreBeforeChangingProfileAndStartingTheNewCore() throws Exception {
        ProfileSwitch change = new ProfileSwitch("next");
        List<String> calls = new ArrayList<>();
        assertTrue(change.execute(() -> calls.add("stop"), () -> calls.add("activate"), () -> calls.add("start")));
        assertEquals(List.of("stop", "activate", "start"), calls);
        assertFalse(change.execute(() -> calls.add("stop"), () -> calls.add("activate"), () -> calls.add("start")));
        assertEquals(3, calls.size());
    }

    @Test public void cancellationBeforeExecutionDoesNotSwitchOrStart() throws Exception {
        ProfileSwitch change = new ProfileSwitch("next");
        change.cancel();
        assertFalse(change.execute(() -> fail("stop"), () -> fail("activate"), () -> fail("start")));
    }

    @Test public void cancellationWhileStoppingPreventsActivationAndRestart() throws Exception {
        ProfileSwitch change = new ProfileSwitch("next");
        CountDownLatch stopping = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                assertFalse(change.execute(() -> {
                    stopping.countDown();
                    assertTrue(stopped.await(5, TimeUnit.SECONDS));
                }, () -> fail("activate"), () -> fail("start")));
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        worker.start();
        try {
            assertTrue(stopping.await(5, TimeUnit.SECONDS));
            change.cancel();
        } finally {
            stopped.countDown();
            worker.join(5000);
        }
        assertFalse(worker.isAlive());
        assertNull(failure.get());
    }

    @Test public void cancellationAfterActivationPreventsStartingTheSelectedProfile() throws Exception {
        ProfileSwitch change = new ProfileSwitch("next");
        assertFalse(change.execute(() -> {}, change::cancel, () -> fail("start")));
    }

    @Test public void failedStopOrActivationNeverStartsAnotherCore() {
        for (boolean failStop : new boolean[]{true, false}) {
            ProfileSwitch change = new ProfileSwitch("next");
            assertThrows(IOException.class, () -> change.execute(() -> {
                if (failStop) throw new IOException("stop failed");
            }, () -> {
                if (failStop) fail("activate");
                throw new IOException("activation failed");
            }, () -> fail("start")));
        }
    }
}
