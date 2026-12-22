package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.retry.NoRetryStrategy;
import com.microsoft.azure.vmagent.retry.RetryStrategy;
import com.microsoft.azure.vmagent.util.ExecutionEngine;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * A clean up that outlasts its timeout keeps running, so the next runs must not start a second one.
 */
class OverlappingCleanUpTest {

    @Test
    void cleanUpIsSkippedWhileThePreviousOneIsStillRunning() throws Exception {
        AzureVMAgentCleanUpTask task = new AzureVMAgentCleanUpTask();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicInteger runs = new AtomicInteger();

        task.execute(() -> {
            runs.incrementAndGet();
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            finished.countDown();
        }, 50, TimeUnit.MILLISECONDS);
        try {
            // the first clean up timed out but is still running
            assertThat(started.await(10, TimeUnit.SECONDS), is(true));
            task.execute(runs::incrementAndGet, 50, TimeUnit.MILLISECONDS);
            assertThat(runs.get(), is(1));
        } finally {
            release.countDown();
        }
        assertThat(finished.await(10, TimeUnit.SECONDS), is(true));
        // the flag is reset just after the clean up returns
        for (int i = 0; i < 100 && runs.get() == 1; i++) {
            task.execute(runs::incrementAndGet, 10, TimeUnit.SECONDS);
            Thread.sleep(10);
        }
        assertThat(runs.get(), is(2));
    }

    @Test
    void failedCleanUpDoesNotStopTheNextOne() throws Exception {
        AzureVMAgentCleanUpTask task = new AzureVMAgentCleanUpTask();
        AtomicInteger runs = new AtomicInteger();

        task.execute(() -> {
            runs.incrementAndGet();
            throw new IllegalStateException("Azure is down");
        }, 10, TimeUnit.SECONDS);
        assertThat(runs.get(), is(1));
        // the flag is reset just after the failed clean up returns, so a run just before that is skipped
        for (int i = 0; i < 100 && runs.get() == 1; i++) {
            task.execute(runs::incrementAndGet, 10, TimeUnit.SECONDS);
            Thread.sleep(10);
        }

        assertThat(runs.get(), is(2));
    }

    @Test
    void anAgentIsNotQueuedForCleanUpAgainWhileItsPreviousCleanUpRuns() throws Exception {
        ExecutionEngine engine = new ExecutionEngine();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger runs = new AtomicInteger();

        Future<Void> first = AzureVMAgentCleanUpTask.submitOnce(engine, "agent-1", () -> {
            runs.incrementAndGet();
            started.countDown();
            release.await();
            return null;
        }, new NoRetryStrategy());
        try {
            assertThat(first, notNullValue());
            assertThat(started.await(10, TimeUnit.SECONDS), is(true));
            // which the clean up checks before anything else, such as removing a node whose VM looks gone
            assertThat(AzureVMAgentCleanUpTask.isBeingCleanedUp("agent-1"), is(true));
            // still waiting for the agent: a later clean up doesn't queue it again, but other agents are queued
            assertThat(AzureVMAgentCleanUpTask.submitOnce(engine, "agent-1", () -> {
                runs.incrementAndGet();
                return null;
            }, new NoRetryStrategy()), nullValue());
            Future<Void> other = AzureVMAgentCleanUpTask.submitOnce(engine, "agent-2", () -> null,
                    new NoRetryStrategy());
            assertThat(other, notNullValue());
            other.get(10, TimeUnit.SECONDS);
        } finally {
            release.countDown();
        }
        first.get(10, TimeUnit.SECONDS);
        assertThat(runs.get(), is(1));

        // once it finished, the agent can be queued again
        Future<Void> again = AzureVMAgentCleanUpTask.submitOnce(engine, "agent-1", () -> {
            runs.incrementAndGet();
            return null;
        }, new NoRetryStrategy());
        assertThat(again, notNullValue());
        again.get(10, TimeUnit.SECONDS);
        assertThat(runs.get(), is(2));
    }

    @Test
    void anAgentStaysClaimedThroughTheRetriesOfItsCleanUp() throws Exception {
        ExecutionEngine engine = new ExecutionEngine();
        CountDownLatch retrying = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger attempts = new AtomicInteger();
        // one retry, at once
        RetryStrategy once = new NoRetryStrategy() {
            @Override
            public void handleRetry(Exception e) throws AzureCloudException {
                if (attempts.get() > 1) {
                    throw AzureCloudException.create("no more retries", e);
                }
            }
        };

        Future<Void> first = AzureVMAgentCleanUpTask.submitOnce(engine, "agent-4", () -> {
            if (attempts.incrementAndGet() > 1) {
                retrying.countDown();
                release.await();
            }
            throw new IllegalStateException("Azure is busy");
        }, once);
        try {
            // failed once and retrying: the agent isn't queued again
            assertThat(retrying.await(10, TimeUnit.SECONDS), is(true));
            assertThat(AzureVMAgentCleanUpTask.submitOnce(engine, "agent-4", () -> null, new NoRetryStrategy()),
                    nullValue());
        } finally {
            release.countDown();
        }
        assertThrows(ExecutionException.class, () -> first.get(10, TimeUnit.SECONDS));
        assertThat(attempts.get(), is(2));

        // the retries are over, so the next clean up queues it again
        Future<Void> again = AzureVMAgentCleanUpTask.submitOnce(engine, "agent-4", () -> null,
                new NoRetryStrategy());
        assertThat(again, notNullValue());
        again.get(10, TimeUnit.SECONDS);
    }

    @Test
    void anAgentWhoseCleanUpCouldNotBeQueuedIsNotLeftClaimed() {
        ExecutionEngine engine = new ExecutionEngine() {
            @Override
            public <T> Future<T> executeAsync(Callable<T> task, RetryStrategy retryStrategy) {
                throw new OutOfMemoryError("unable to create native thread");
            }
        };

        assertThrows(OutOfMemoryError.class, () -> AzureVMAgentCleanUpTask.submitOnce(engine, "agent-3",
                () -> null, new NoRetryStrategy()));

        assertThat(AzureVMAgentCleanUpTask.isBeingCleanedUp("agent-3"), is(false));
    }
}
