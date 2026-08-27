package dev.tinyflow.core.test;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import dev.tinyflow.core.chain.*;
import dev.tinyflow.core.chain.repository.ChainDefinitionRepository;
import dev.tinyflow.core.chain.repository.InMemoryChainStateRepository;
import dev.tinyflow.core.chain.repository.InMemoryNodeStateRepository;
import dev.tinyflow.core.chain.repository.LocalChainLock;
import dev.tinyflow.core.chain.runtime.*;
import dev.tinyflow.core.node.BaseNode;
import dev.tinyflow.core.node.EndNode;
import dev.tinyflow.core.node.HttpNode;
import dev.tinyflow.core.node.StartNode;
import dev.tinyflow.core.parser.ChainParser;
import org.junit.Test;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Regression coverage for scheduler, lifecycle, topology and parser invariants. */
public class ReliabilityRegressionTest {

    @Test
    public void dueTriggerIsClaimedOnceWhileWorkerIsBusy() throws Exception {
        InMemoryTriggerStore store = new InMemoryTriggerStore();
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
        ExecutorService worker = Executors.newFixedThreadPool(2);
        TriggerScheduler triggerScheduler = new TriggerScheduler(store, scheduler, worker, 1000L);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger executions = new AtomicInteger();
        triggerScheduler.registerConsumer((trigger, ignored) -> {
            executions.incrementAndGet();
            entered.countDown();
            try {
                release.await(4, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        try {
            Trigger trigger = trigger("busy", System.currentTimeMillis());
            triggerScheduler.schedule(trigger);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            Thread.sleep(2200L);
            assertEquals("periodic scan must not redeliver a claimed trigger", 1, executions.get());
            release.countDown();
            assertTrue(awaitRemoved(store, trigger.getId()));
        } finally {
            release.countDown();
            triggerScheduler.shutdown();
        }
    }

    @Test
    public void immediateTriggersAreEachDeliveredOnce() throws Exception {
        InMemoryTriggerStore store = new InMemoryTriggerStore();
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
        ExecutorService worker = Executors.newFixedThreadPool(4);
        TriggerScheduler triggerScheduler = new TriggerScheduler(store, scheduler, worker, 1000L);
        int triggerCount = 50;
        CountDownLatch delivered = new CountDownLatch(triggerCount);
        AtomicInteger executions = new AtomicInteger();
        triggerScheduler.registerConsumer((trigger, ignored) -> {
            executions.incrementAndGet();
            delivered.countDown();
        });
        try {
            for (int i = 0; i < triggerCount; i++) {
                triggerScheduler.schedule(trigger("immediate-" + i, System.currentTimeMillis()));
            }
            assertTrue(delivered.await(5, TimeUnit.SECONDS));
            assertEquals(triggerCount, executions.get());
        } finally {
            triggerScheduler.shutdown();
        }
    }

    @Test
    public void pendingTriggerSurvivesConsumerRegistrationDelay() throws Exception {
        InMemoryTriggerStore store = new InMemoryTriggerStore();
        Trigger trigger = trigger("recovered", System.currentTimeMillis());
        store.save(trigger);
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        TriggerScheduler triggerScheduler = new TriggerScheduler(store, scheduler, worker, 1000L);
        CountDownLatch delivered = new CountDownLatch(1);

        try {
            Thread.sleep(150L);
            assertNotNull("startup must not discard work before registration", store.find(trigger.getId()));
            triggerScheduler.registerConsumer((received, ignored) -> delivered.countDown());
            assertTrue(delivered.await(2, TimeUnit.SECONDS));
            assertTrue(awaitRemoved(store, trigger.getId()));
        } finally {
            triggerScheduler.shutdown();
        }
    }

    @Test
    public void manualFireClaimsOnceAndSetsTriggerContext() throws Exception {
        InMemoryTriggerStore store = new InMemoryTriggerStore();
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
        ExecutorService worker = Executors.newFixedThreadPool(2);
        TriggerScheduler triggerScheduler = new TriggerScheduler(store, scheduler, worker, 1000L);
        Trigger trigger = trigger("manual", System.currentTimeMillis() + 60_000L);
        trigger.setType(TriggerType.EVENT);
        store.save(trigger);
        CountDownLatch delivered = new CountDownLatch(1);
        AtomicInteger count = new AtomicInteger();
        AtomicReference<Trigger> context = new AtomicReference<>();
        triggerScheduler.registerConsumer((received, ignored) -> {
            count.incrementAndGet();
            context.set(TriggerContext.getCurrentTrigger());
            delivered.countDown();
        });

        try {
            assertTrue(triggerScheduler.fire(trigger.getId()));
            assertFalse("a claimed trigger cannot be fired twice", triggerScheduler.fire(trigger.getId()));
            assertTrue(delivered.await(2, TimeUnit.SECONDS));
            assertEquals(1, count.get());
            assertSame(trigger, context.get());
        } finally {
            triggerScheduler.shutdown();
        }
    }

    @Test
    public void fanInNodeExecutesOnlyAfterAllInboundEdges() {
        ChainDefinition definition = new ChainDefinition();
        definition.setId("fan-in-definition");
        StartNode start = node(new StartNode(), "start");
        CountingNode left = node(new CountingNode(), "left");
        CountingNode right = node(new CountingNode(), "right");
        CountingNode join = node(new CountingNode(), "join");
        EndNode end = node(new EndNode(), "end");
        definition.addNode(start);
        definition.addNode(left);
        definition.addNode(right);
        definition.addNode(join);
        definition.addNode(end);
        definition.addEdge(edge("s-left", "start", "left"));
        definition.addEdge(edge("s-right", "start", "right"));
        definition.addEdge(edge("left-join", "left", "join"));
        definition.addEdge(edge("right-join", "right", "join"));
        definition.addEdge(edge("join-end", "join", "end"));

        ChainExecutor executor = new ChainExecutor(repository(definition),
                new InMemoryChainStateRepository(), new InMemoryNodeStateRepository());
        try {
            Map<String, Object> result = executor.execute("fan-in-definition", Collections.emptyMap(),
                    Collections.emptyMap(), 10, TimeUnit.SECONDS);
            assertEquals(1, join.executions.get());
            assertNotNull(result);
        } finally {
            executor.close();
        }
    }

    @Test(expected = ChainException.class)
    public void terminalChainCannotBeResumed() {
        InMemoryChainStateRepository states = new InMemoryChainStateRepository();
        Chain chain = new Chain(new ChainDefinition(), "terminal");
        chain.setChainStateRepository(states);
        chain.setNodeStateRepository(new InMemoryNodeStateRepository());
        states.load("terminal").setStatus(ChainStatus.SUCCEEDED);
        chain.resume(Collections.emptyMap(), Collections.emptyMap());
    }

    @Test(expected = ChainException.class)
    public void runningChainCannotBeStartedTwice() {
        ChainDefinition definition = new ChainDefinition();
        definition.setId("start-once");
        definition.addNode(node(new StartNode(), "start"));
        Chain chain = new Chain(definition, "start-once-state");
        chain.setChainStateRepository(new InMemoryChainStateRepository());
        chain.setNodeStateRepository(new InMemoryNodeStateRepository());
        chain.setEventManager(new EventManager());
        chain.setTriggerScheduler(new TriggerScheduler(new InMemoryTriggerStore(),
                Executors.newScheduledThreadPool(1), Executors.newSingleThreadExecutor(), 1000L));
        chain.start(Collections.emptyMap(), Collections.emptyMap());
        try {
            chain.start(Collections.emptyMap(), Collections.emptyMap());
        } finally {
            chain.getTriggerScheduler().shutdown();
        }
    }

    @Test
    public void dispatchFailureMarksExistingStateFailed() throws Exception {
        InMemoryChainStateRepository states = new InMemoryChainStateRepository();
        ChainState state = states.load("dispatch-failure");
        state.setChainDefinitionId("missing-definition");
        state.setStatus(ChainStatus.RUNNING);
        InMemoryTriggerStore store = new InMemoryTriggerStore();
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        TriggerScheduler triggerScheduler = new TriggerScheduler(store, scheduler, worker, 1000L);
        ChainExecutor executor = new ChainExecutor(id -> null, states,
                new InMemoryNodeStateRepository(), triggerScheduler);
        Trigger trigger = trigger("dispatch-failure-trigger", System.currentTimeMillis());
        trigger.setStateInstanceId("dispatch-failure");
        trigger.setNodeId("node");

        try {
            triggerScheduler.schedule(trigger);
            long deadline = System.currentTimeMillis() + 2000L;
            while (states.load("dispatch-failure").getStatus() != ChainStatus.FAILED
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L);
            }
            assertEquals(ChainStatus.FAILED, states.load("dispatch-failure").getStatus());
            assertNotNull(states.load("dispatch-failure").getError());
        } finally {
            executor.close();
            triggerScheduler.shutdown();
        }
    }

    @Test
    public void defaultExecutorsUseIndependentSchedulers() {
        ChainExecutor first = new ChainExecutor(id -> null, new InMemoryChainStateRepository(),
                new InMemoryNodeStateRepository());
        ChainExecutor second = new ChainExecutor(id -> null, new InMemoryChainStateRepository(),
                new InMemoryNodeStateRepository());
        try {
            assertNotSame(first.getTriggerScheduler(), second.getTriggerScheduler());
        } finally {
            first.close();
            second.close();
        }
    }

    @Test
    public void closingExecutorUnregistersFromExternalScheduler() throws Exception {
        InMemoryTriggerStore store = new InMemoryTriggerStore();
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        TriggerScheduler triggerScheduler = new TriggerScheduler(store, scheduler, worker, 1000L);
        ChainExecutor executor = new ChainExecutor(id -> null, new InMemoryChainStateRepository(),
                new InMemoryNodeStateRepository(), triggerScheduler);
        Trigger trigger = trigger("after-close", System.currentTimeMillis());
        try {
            executor.close();
            triggerScheduler.schedule(trigger);
            Thread.sleep(250L);
            assertNotNull("closed executor must not consume external scheduler work", store.find(trigger.getId()));
        } finally {
            triggerScheduler.shutdown();
        }
    }

    @Test(expected = ChainDefinitionNotFoundException.class)
    public void executeNodeReportsMissingDefinitionInsteadOfNullPointer() {
        ChainExecutor executor = new ChainExecutor(id -> null, new InMemoryChainStateRepository(),
                new InMemoryNodeStateRepository());
        try {
            executor.executeNode("missing", "node", Collections.emptyMap());
        } finally {
            executor.close();
        }
    }

    @Test
    public void parserRejectsUnknownTypesAndAcceptsMissingEdgesAsEmpty() {
        JSONObject root = JSON.parseObject("{\"nodes\":[{\"id\":\"s\",\"type\":\"startNode\",\"data\":{}}]}");
        ChainDefinition definition = ChainParser.builder().build().parse(root, root.getJSONArray("nodes"), null);
        assertNotNull(definition);
        assertTrue(definition.getEdges() == null || definition.getEdges().isEmpty());

        JSONObject unknown = JSON.parseObject("{\"nodes\":[{\"id\":\"x\",\"type\":\"unknown\",\"data\":{}}],\"edges\":[]}");
        try {
            ChainParser.builder().build().parse(unknown.toJSONString());
            fail("unknown node type must fail at parse time");
        } catch (ChainException expected) {
            assertTrue(expected.getMessage().contains("Unknown node type"));
        }

        JSONObject missingType = JSON.parseObject("{\"nodes\":[{\"id\":\"x\"}],\"edges\":[]}");
        try {
            ChainParser.builder().build().parse(missingType.toJSONString());
            fail("node without a type must fail at parse time");
        } catch (ChainException expected) {
            assertTrue(expected.getMessage().contains("Node type is required"));
        }

        JSONObject missingId = JSON.parseObject("{\"nodes\":[{\"type\":\"startNode\",\"data\":{}}],\"edges\":[]}");
        try {
            ChainParser.builder().build().parse(missingId.toJSONString());
            fail("node without an id must fail at parse time");
        } catch (ChainException expected) {
            assertTrue(expected.getMessage().contains("Node id is required"));
        }

        JSONObject missingEdgeId = JSON.parseObject("{\"nodes\":[{\"id\":\"s\",\"type\":\"startNode\",\"data\":{}},{\"id\":\"e\",\"type\":\"endNode\",\"data\":{}}],\"edges\":[{\"source\":\"s\",\"target\":\"e\"}]}");
        try {
            ChainParser.builder().build().parse(missingEdgeId.toJSONString());
            fail("edge without an id must fail at parse time");
        } catch (ChainException expected) {
            assertTrue(expected.getMessage().contains("Edge id, source and target"));
        }

        JSONObject duplicateEdges = JSON.parseObject("{\"nodes\":[{\"id\":\"s\",\"type\":\"startNode\",\"data\":{}},{\"id\":\"e\",\"type\":\"endNode\",\"data\":{}}],\"edges\":[{\"id\":\"same\",\"source\":\"s\",\"target\":\"e\"},{\"id\":\"same\",\"source\":\"s\",\"target\":\"e\"}]}");
        try {
            ChainParser.builder().build().parse(duplicateEdges.toJSONString());
            fail("duplicate edge ids must fail at parse time");
        } catch (ChainException expected) {
            assertTrue(expected.getMessage().contains("Duplicate edge id"));
        }
    }

    @Test
    public void httpNodeLimitsChunkedResponsesWithoutContentLength() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/large", exchange -> {
            byte[] body = "0123456789".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        String previousLimit = System.getProperty("tinyflow.http.maxResponseBytes");
        System.setProperty("tinyflow.http.maxResponseBytes", "4");
        try {
            HttpNode node = new HttpNode();
            node.setUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/large");
            node.setMethod("GET");
            Chain chain = new Chain(new ChainDefinition(), "http-limit");
            chain.setChainStateRepository(new InMemoryChainStateRepository());
            chain.setNodeStateRepository(new InMemoryNodeStateRepository());
            try {
                node.execute(chain);
                fail("chunked response must be rejected after the configured limit");
            } catch (RuntimeException expected) {
                assertTrue(expected.getMessage().contains("HTTP request failed"));
                assertTrue(expected.getCause().getMessage().contains("exceeds configured limit"));
            }
        } finally {
            if (previousLimit == null) System.clearProperty("tinyflow.http.maxResponseBytes");
            else System.setProperty("tinyflow.http.maxResponseBytes", previousLimit);
            server.stop(0);
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void httpNodeRejectsNonHttpSchemesBeforeConnecting() {
        HttpNode node = new HttpNode();
        node.setUrl("file:///tmp/tinyflow");
        node.setMethod("GET");
        Chain chain = new Chain(new ChainDefinition(), "http-url");
        chain.setChainStateRepository(new InMemoryChainStateRepository());
        chain.setNodeStateRepository(new InMemoryNodeStateRepository());
        node.execute(chain);
    }

    @Test
    public void fixedDefaultsAndDecimalNumbersAreResolved() {
        ChainState state = new ChainState();
        CountingNode node = node(new CountingNode(), "params");
        Parameter fallback = new Parameter();
        fallback.setName("fallback");
        fallback.setRefType(RefType.FIXED);
        fallback.setDefaultValue("default");
        Parameter decimal = new Parameter();
        decimal.setName("decimal");
        decimal.setRefType(RefType.FIXED);
        decimal.setValue("1.25");
        decimal.setDataType(DataType.Number);
        node.setParameters(java.util.Arrays.asList(fallback, decimal));

        Map<String, Object> values = state.resolveParameters(node);
        assertEquals("default", values.get("fallback"));
        assertEquals("1.25", values.get("decimal").toString());

        decimal.setValue("1e3");
        assertEquals("1E+3", state.resolveParameters(node).get("decimal").toString());
    }

    @Test
    public void joinTriggerStateLazilyInitializesForOlderPersistedStates() {
        NodeState state = new NodeState();
        state.setPendingTriggerEdgeIds(null);
        state.recordTrigger("edge");
        assertEquals(Collections.singletonList("edge"), state.getPendingTriggerEdgeIds());
    }

    @Test
    public void localLockCloseIsIdempotent() {
        LocalChainLock lock = new LocalChainLock("idempotent", 0, TimeUnit.MILLISECONDS);
        assertTrue(lock.isAcquired());
        lock.close();
        lock.close();
    }

    private static Trigger trigger(String id, long at) {
        Trigger trigger = new Trigger();
        trigger.setId(id);
        trigger.setTriggerAt(at);
        return trigger;
    }

    private static boolean awaitRemoved(InMemoryTriggerStore store, String id) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 2000L;
        while (store.find(id) != null && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L);
        }
        return store.find(id) == null;
    }

    private static <T extends Node> T node(T node, String id) {
        node.setId(id);
        return node;
    }

    private static Edge edge(String id, String source, String target) {
        Edge edge = new Edge();
        edge.setId(id);
        edge.setSource(source);
        edge.setTarget(target);
        return edge;
    }

    private static ChainDefinitionRepository repository(final ChainDefinition definition) {
        return id -> definition.getId().equals(id) ? definition : null;
    }

    private static class CountingNode extends BaseNode {
        private final AtomicInteger executions = new AtomicInteger();

        @Override
        public Map<String, Object> execute(Chain chain) {
            executions.incrementAndGet();
            return Collections.<String, Object>singletonMap("value", getId());
        }
    }
}
