package dev.tinyflow.core.test;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import dev.tinyflow.core.chain.ChainDefinition;
import dev.tinyflow.core.chain.Chain;
import dev.tinyflow.core.chain.ChainSuspendException;
import dev.tinyflow.core.chain.NodeState;
import dev.tinyflow.core.node.ConfirmNode;
import dev.tinyflow.core.chain.runtime.InMemoryTriggerStore;
import dev.tinyflow.core.chain.runtime.Trigger;
import dev.tinyflow.core.parser.ChainParser;
import dev.tinyflow.core.chain.repository.ChainDefinitionRepository;
import dev.tinyflow.core.chain.repository.InMemoryChainStateRepository;
import dev.tinyflow.core.chain.repository.InMemoryNodeStateRepository;
import dev.tinyflow.core.chain.runtime.ChainExecutor;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.Collections;

import static org.junit.Assert.*;

public class CoreBehaviorTest {

    @Test
    public void triggerStoreReturnsOnlyDueTriggers() {
        InMemoryTriggerStore store = new InMemoryTriggerStore();
        Trigger due = trigger("due", 100L);
        Trigger future = trigger("future", 200L);
        store.save(due);
        store.save(future);

        // 扫描边界包含等于当前时间的触发器，但不能提前取出未来触发器。
        List<Trigger> result = store.findDue(100L);

        assertEquals(1, result.size());
        assertEquals("due", result.get(0).getId());
        assertEquals(2, store.findAllPending().size());
    }

    @Test
    public void parserKeepsSingleNodeDefinitionWithoutEdges() {
        JSONObject root = JSON.parseObject("{\"nodes\":[{\"id\":\"start\",\"type\":\"startNode\",\"data\":{}}],\"edges\":[]}");
        JSONArray nodes = root.getJSONArray("nodes");
        JSONArray edges = root.getJSONArray("edges");

        ChainDefinition definition = ChainParser.builder().build().parse(root, nodes, edges);

        assertNotNull(definition);
        assertNotNull(definition.getNodes());
        assertEquals(1, definition.getNodes().size());
        assertTrue(definition.getEdges() == null || definition.getEdges().isEmpty());
    }

    @Test
    public void inMemoryRepositoriesAreInstanceScopedAndVersioned() {
        InMemoryChainStateRepository first = new InMemoryChainStateRepository();
        InMemoryChainStateRepository second = new InMemoryChainStateRepository();

        // 两个执行器不能看到彼此的状态，更新成功后版本号必须递增。
        assertNotSame(first.load("same"), second.load("same"));
        assertEquals(0L, first.load("same").getVersion());
        first.tryUpdate(first.load("same"), java.util.EnumSet.of(dev.tinyflow.core.chain.repository.ChainStateField.MEMORY));
        assertEquals(1L, first.load("same").getVersion());
        assertEquals(0L, second.load("same").getVersion());

        InMemoryNodeStateRepository nodes = new InMemoryNodeStateRepository();
        assertNotSame(nodes.load("chain", "node"), new InMemoryNodeStateRepository().load("chain", "node"));
    }

    @Test(expected = dev.tinyflow.core.chain.ChainStateNotFoundException.class)
    public void resumeRejectsUnknownStateInsteadOfCreatingOne() {
        ChainExecutor executor = new ChainExecutor(new ChainDefinitionRepository() {
            @Override
            public ChainDefinition getChainDefinitionById(String id) {
                return null;
            }
        }, new InMemoryChainStateRepository(), new InMemoryNodeStateRepository());
        executor.resume("missing", Collections.<String, Object>emptyMap());
    }

    @Test
    public void confirmNodeWithoutCustomFieldsStillSuspendsForDefaultConfirmation() {
        ConfirmNode node = new ConfirmNode();
        node.setId("confirm");
        Chain chain = new Chain(new ChainDefinition(), "confirm-state");
        chain.setChainStateRepository(new InMemoryChainStateRepository());
        chain.setNodeStateRepository(new InMemoryNodeStateRepository());
        chain.setEventManager(new dev.tinyflow.core.chain.EventManager());

        try {
            node.execute(chain);
            fail("confirm node should suspend until a form value is supplied");
        } catch (ChainSuspendException expected) {
            assertEquals(1, expected.getSuspendParameters().size());
            assertEquals("confirm__confirm", expected.getSuspendParameters().get(0).getName());
        }
    }

    @Test
    public void nodeStateRecordsConcurrentEdgesWithoutLoss() throws Exception {
        final NodeState state = new NodeState();
        int workers = 8;
        int recordsPerWorker = 250;
        final CountDownLatch ready = new CountDownLatch(workers);
        final CountDownLatch done = new CountDownLatch(workers);
        List<Thread> threads = new ArrayList<Thread>();
        // 用屏障让所有线程同时开始，稳定复现异步节点并发追加边 ID 的场景。
        for (int i = 0; i < workers; i++) {
            final int worker = i;
            Thread thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    ready.countDown();
                    try {
                        ready.await();
                        for (int j = 0; j < recordsPerWorker; j++) {
                            state.recordTrigger(worker + "-" + j);
                            state.recordExecute(worker + "-" + j);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                }
            });
            threads.add(thread);
            thread.start();
        }
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertEquals(workers * recordsPerWorker, state.getTriggerCount().get());
        assertEquals(workers * recordsPerWorker, state.getExecuteCount().get());
        assertEquals(workers * recordsPerWorker, state.getTriggerEdgeIds().size());
        assertEquals(workers * recordsPerWorker, state.getExecuteEdgeIds().size());
    }

    private static Trigger trigger(String id, long at) {
        Trigger trigger = new Trigger();
        trigger.setId(id);
        trigger.setTriggerAt(at);
        return trigger;
    }
}
