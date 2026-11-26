package com.DocSystem.agent.office;

import com.DocSystem.agent.run.RunCancellation;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class TestOfficeVerificationCapacity {
    public static void main(String[] args) throws Exception {
        require(OfficeVerificationProcess.CAPACITY.isFair(), "Capacity must remain fair");
        OfficeVerificationProcess.CAPACITY.acquire();
        try {
            long start = System.nanoTime();
            require(!OfficeVerificationProcess.acquireCapacity(20), "Held capacity must time out");
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            require(elapsed >= 15 && elapsed < 2000, "20 ms timeout must be bounded, elapsed=" + elapsed);
            require(OfficeVerificationProcess.CAPACITY.availablePermits() == 0, "Timeout must not release its peer's permit");
        } finally { OfficeVerificationProcess.CAPACITY.release(); }
        testPeerRelease();
        testCancellation(false);
        testCancellation(true);
        RunCancellation cancelled = new RunCancellation(); cancelled.cancel(); cancelled.bind();
        try {
            try {
                OfficeVerificationProcess.acquireCapacity(20);
                throw new AssertionError("Already cancelled request must not acquire free capacity");
            } catch (CancellationException expected) { }
        } finally { cancelled.unbind(); }
        require(OfficeVerificationProcess.acquireCapacity(20), "Capacity must remain reusable after cancellation");
        try {
            require(OfficeVerificationProcess.CAPACITY.availablePermits() == 0, "Only one worker permit may exist");
        } finally { OfficeVerificationProcess.CAPACITY.release(); }
        System.out.println("TestOfficeVerificationCapacity: timeout, peer release, cancellation, interrupt and single capacity passed");
    }

    private static void testPeerRelease() throws Exception {
        AtomicReference<Throwable> failed = new AtomicReference<>();
        Thread waiter = new Thread(() -> {
            try {
                require(OfficeVerificationProcess.acquireCapacity(2000), "Peer release must allow acquisition");
                try { require(OfficeVerificationProcess.CAPACITY.availablePermits() == 0, "Waiter must own the only permit"); }
                finally { OfficeVerificationProcess.CAPACITY.release(); }
            } catch (Throwable error) { failed.set(error); }
        });
        OfficeVerificationProcess.CAPACITY.acquire();
        try {
            waiter.start(); awaitQueued(waiter);
        } finally {
            OfficeVerificationProcess.CAPACITY.release();
            waiter.join(3000);
            if (waiter.isAlive()) { waiter.interrupt(); waiter.join(3000); }
        }
        require(!waiter.isAlive() && failed.get() == null, "Waiter must succeed: " + failed.get());
        require(OfficeVerificationProcess.CAPACITY.availablePermits() == 1, "Peer release must not inflate capacity");
    }

    private static void testCancellation(boolean interrupt) throws Exception {
        RunCancellation cancellation = new RunCancellation();
        AtomicReference<Throwable> failed = new AtomicReference<>();
        Thread waiter = new Thread(() -> {
            cancellation.bind();
            try {
                if (OfficeVerificationProcess.acquireCapacity(60000)) OfficeVerificationProcess.CAPACITY.release();
                failed.set(new AssertionError("Stopped waiter returned normally"));
            } catch (CancellationException expected) {
                if (interrupt && !Thread.currentThread().isInterrupted())
                    failed.set(new AssertionError("Interrupt flag must be preserved"));
            } catch (Throwable error) { failed.set(error); }
            finally { cancellation.unbind(); }
        });
        OfficeVerificationProcess.CAPACITY.acquire();
        try {
            waiter.start(); awaitQueued(waiter);
            if (interrupt) waiter.interrupt(); else cancellation.cancel();
            waiter.join(2000);
            require(!waiter.isAlive() && failed.get() == null, "Stop must cancel waiting promptly: " + failed.get());
            require(OfficeVerificationProcess.CAPACITY.availablePermits() == 0, "Cancellation must not release its peer's permit");
        } finally {
            cancellation.cancel(); waiter.interrupt(); waiter.join(3000);
            OfficeVerificationProcess.CAPACITY.release();
        }
        require(OfficeVerificationProcess.CAPACITY.availablePermits() == 1, "Cancellation must not leak or inflate capacity");
    }

    private static void awaitQueued(Thread waiter) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!OfficeVerificationProcess.CAPACITY.hasQueuedThreads() && waiter.isAlive() && System.nanoTime() < deadline)
            Thread.sleep(1);
        require(OfficeVerificationProcess.CAPACITY.hasQueuedThreads(), "Waiter must queue while capacity is held");
    }

    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
