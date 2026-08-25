package dev.tinyflow.core.test;

import dev.tinyflow.core.chain.runtime.InMemoryTriggerStore;
import dev.tinyflow.core.chain.runtime.Trigger;
import dev.tinyflow.core.chain.runtime.TriggerScheduler;
import dev.tinyflow.core.chain.runtime.TriggerType;
import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** 验证触发器的持久化、延迟执行、取消和执行后清理行为。 */
public class TriggerSchedulerTest {

    @Test
    public void scheduledTriggerIsDeliveredAndRemoved() throws Exception {
        InMemoryTriggerStore store = new InMemoryTriggerStore();
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        TriggerScheduler triggerScheduler = new TriggerScheduler(store, scheduler, worker, 1000L);
        CountDownLatch delivered = new CountDownLatch(1);
        AtomicReference<Trigger> received = new AtomicReference<Trigger>();
        triggerScheduler.registerConsumer((trigger, ignored) -> {
            received.set(trigger);
            delivered.countDown();
        });

        try {
            Trigger trigger = new Trigger();
            trigger.setStateInstanceId("state");
            trigger.setNodeId("node");
            trigger.setType(TriggerType.START);
            trigger.setTriggerAt(System.currentTimeMillis());
            triggerScheduler.schedule(trigger);

            assertTrue(delivered.await(3, TimeUnit.SECONDS));
            assertEquals(trigger.getId(), received.get().getId());
            assertNull(store.find(trigger.getId()));
        } finally {
            triggerScheduler.shutdown();
        }
    }

    @Test
    public void cancelPreventsFutureTriggerFromBeingDelivered() throws Exception {
        InMemoryTriggerStore store = new InMemoryTriggerStore();
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        TriggerScheduler triggerScheduler = new TriggerScheduler(store, scheduler, worker, 1000L);
        CountDownLatch delivered = new CountDownLatch(1);
        triggerScheduler.registerConsumer((trigger, ignored) -> delivered.countDown());

        try {
            Trigger trigger = new Trigger();
            trigger.setTriggerAt(System.currentTimeMillis() + 500L);
            triggerScheduler.schedule(trigger);
            assertTrue(triggerScheduler.cancel(trigger.getId()));
            assertFalse(delivered.await(900, TimeUnit.MILLISECONDS));
        } finally {
            triggerScheduler.shutdown();
        }
    }
}
