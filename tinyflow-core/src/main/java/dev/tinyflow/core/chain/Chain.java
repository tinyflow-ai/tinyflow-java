/**
 * Copyright (c) 2025-2026, Michael Yang 杨福海 (fuhai999@gmail.com).
 * <p>
 * Licensed under the GNU Lesser General Public License (LGPL) ,Version 3.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.gnu.org/licenses/lgpl-3.0.txt
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package dev.tinyflow.core.chain;

import dev.tinyflow.core.chain.event.*;
import dev.tinyflow.core.chain.repository.*;
import dev.tinyflow.core.chain.runtime.*;
import dev.tinyflow.core.util.CollectionUtil;
import dev.tinyflow.core.util.StringUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;


public class Chain {

    private static final Logger log = LoggerFactory.getLogger(Chain.class);
    private static final ThreadLocal<Chain> EXECUTION_THREAD_LOCAL = new ThreadLocal<>();


    // 30 seconds total timeout
    public static final long DEFAULT_STATE_UPDATE_TIMEOUT_MS = 30_000;

    // Maximum delay between retries
    public static final long DEFAULT_STATE_UPDATE_MAX_RETRY_DELAY_MS = 100;


    protected final ChainDefinition definition;
    protected String stateInstanceId;

    //    protected final ChainState state;
    protected ChainStateRepository chainStateRepository;
    protected NodeStateRepository nodeStateRepository;
    protected EventManager eventManager;
    protected TriggerScheduler triggerScheduler;

    protected long stateUpdateTimeoutMs = DEFAULT_STATE_UPDATE_TIMEOUT_MS;
    protected long stateUpdateMaxRetryDelayMs = DEFAULT_STATE_UPDATE_MAX_RETRY_DELAY_MS;

    public static Chain currentChain() {
        return EXECUTION_THREAD_LOCAL.get();
    }

    public Chain(ChainDefinition definition, String stateInstanceId) {
        this.definition = definition;
        this.stateInstanceId = stateInstanceId;
    }

    public void notifyEvent(Event event) {
        eventManager.notifyEvent(event, this);
    }

    public void setStatusAndNotifyEvent(ChainStatus status) {
        AtomicReference<ChainStatus> before = new AtomicReference<>();
        updateStateSafely(state -> {
            before.set(state.getStatus());
            state.setStatus(status);
            return EnumSet.of(ChainStateField.STATUS);
        });
        notifyEvent(new ChainStatusChangeEvent(this, status, before.get()));
    }

    public void setStatusAndNotifyEvent(String stateInstanceId, ChainStatus status) {
        AtomicReference<ChainStatus> before = new AtomicReference<>();
        updateStateSafely(stateInstanceId, state -> {
            before.set(state.getStatus());
            state.setStatus(status);
            return EnumSet.of(ChainStateField.STATUS);
        });
        notifyEvent(new ChainStatusChangeEvent(this, status, before.get()));
    }

    /**
     * Safely updates the chain state with optimistic locking and retry-on-conflict.
     *
     * @param modifier the modifier that applies changes and declares updated fields
     * @throws ChainUpdateTimeoutException if update cannot succeed within timeout
     */
    public ChainState updateStateSafely(ChainStateModifier modifier) {
        return updateStateSafely(this.stateInstanceId, modifier);
    }


    public ChainState updateStateSafely(String stateInstanceId, ChainStateModifier modifier) {
        return executeWithLock(stateInstanceId, stateUpdateTimeoutMs, TimeUnit.MILLISECONDS, () -> {
            long startTime = System.currentTimeMillis();
            int attempt = 0;
            ChainState current = null;
            while (System.currentTimeMillis() - startTime < stateUpdateTimeoutMs) {
                current = chainStateRepository.load(stateInstanceId);
                if (current == null) {
                    throw new IllegalStateException("Chain state not found: " + stateInstanceId);
                }

                EnumSet<ChainStateField> updatedFields = modifier.modify(current);
                if (updatedFields == null || updatedFields.isEmpty()) {
                    return current; // No actual changes, exit early
                }

                if (chainStateRepository.tryUpdate(current, updatedFields)) {
                    return current;
                }

                // Prepare next retry
                attempt++;
                long nextDelay = calculateNextRetryDelay(attempt, stateUpdateMaxRetryDelayMs);
                sleepUninterruptibly(nextDelay);
            }

            // Timeout reached
            assert current != null;
            String msg = String.format(
                    "Chain state update timeout after %d ms (instanceId: %s)",
                    stateUpdateTimeoutMs, current.getInstanceId()
            );
            log.warn(msg);
            throw new ChainUpdateTimeoutException(msg);
        });
    }


    public NodeState updateNodeStateSafely(String nodeId, NodeStateModifier modifier) {
        return this.updateNodeStateSafely(this.stateInstanceId, nodeId, modifier);
    }

    public NodeState updateNodeStateSafely(String stateInstanceId, String nodeId, NodeStateModifier modifier) {
        return executeWithLock(stateInstanceId, stateUpdateTimeoutMs, TimeUnit.MILLISECONDS, () -> {
            long startTime = System.currentTimeMillis();
            int attempt = 0;

            while (System.currentTimeMillis() - startTime < stateUpdateTimeoutMs) {
                // 1. 加载最新 ChainState（获取 chainVersion）
                ChainState chainState = chainStateRepository.load(stateInstanceId);
                if (chainState == null) {
                    throw new IllegalStateException("Chain state not found");
                }

                // 2. 加载 NodeState
                NodeState nodeState = nodeStateRepository.load(stateInstanceId, nodeId);
                if (nodeState == null) {
                    nodeState = new NodeState();
                    nodeState.setChainInstanceId(chainState.getInstanceId());
                    nodeState.setNodeId(nodeId);
                }

                // 3. 应用修改
                EnumSet<NodeStateField> updatedFields = modifier.modify(nodeState);

                if (updatedFields == null || updatedFields.isEmpty()) {
                    return nodeState;
                }

                // 4. 尝试更新（传入 chainVersion 保证一致性）
                if (nodeStateRepository.tryUpdate(nodeState, updatedFields, chainState.getVersion())) {
                    return nodeState;
                }

                // 5. 退避重试
                attempt++;
                sleepUninterruptibly(calculateNextRetryDelay(attempt, stateUpdateMaxRetryDelayMs));
            }

            throw new ChainUpdateTimeoutException("Node state update timeout");
        });
    }


    /**
     * Calculates the next retry delay using exponential backoff with jitter.
     *
     * @param attempt    the current retry attempt (1-based)
     * @param maxDelayMs the maximum delay in milliseconds
     * @return the delay in milliseconds to wait before next retry
     */
    private long calculateNextRetryDelay(int attempt, long maxDelayMs) {
        // Base delay: 10ms * (2^(attempt-1))
        long baseDelay = 10L * (1L << (attempt - 1));

        // Add jitter: ±25% randomness to avoid thundering herd
        double jitterFactor = 0.75 + (Math.random() * 0.5); // [0.75, 1.25)
        long delayWithJitter = (long) (baseDelay * jitterFactor);

        // Clamp between 1ms and maxDelayMs
        return Math.max(1L, Math.min(delayWithJitter, maxDelayMs));
    }

    /**
     * Sleeps for the specified duration, silently ignoring interrupts
     * but preserving the interrupt status.
     *
     * @param millis the length of time to sleep in milliseconds
     */
    private void sleepUninterruptibly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // Preserve interrupt status
            // Do NOT throw here — we want to continue retrying
        }
    }


    public void start(Map<String, Object> variables, Map<String, Object> environment) {
        Trigger prev = TriggerContext.getCurrentTrigger();
        try {
            // start 可能在 node 里执行一个新的 chain 的情况，
            // 需要清空父级 chain 的 Trigger
            TriggerContext.setCurrentTrigger(null);
            updateStateSafely(state -> {
                EnumSet<ChainStateField> fields = EnumSet.of(
                        ChainStateField.STATUS,
                        ChainStateField.ACTIVE_TRIGGER_COUNT);
                state.setStatus(ChainStatus.RUNNING);
                state.setActiveTriggerCount(0);

                if (variables != null && !variables.isEmpty()) {
                    state.getMemory().putAll(variables);
                    fields.add(ChainStateField.MEMORY);
                }

                if (environment != null && !environment.isEmpty()) {
                    state.addEnvironment(environment);
                    fields.add(ChainStateField.ENVIRONMENT);
                }

                if (StringUtil.noText(state.getChainDefinitionId())) {
                    state.setChainDefinitionId(definition.getId());
                    fields.add(ChainStateField.CHAIN_DEFINITION_ID);
                }

                return fields;
            });

            notifyEvent(new ChainStartEvent(this, variables));
            setStatusAndNotifyEvent(ChainStatus.RUNNING);

            // 调度入口节点
            List<Node> startNodes = definition.getStartNodes();
            for (Node startNode : startNodes) {
                scheduleNode(startNode, null, TriggerType.START, 0);
            }
        } finally {
            // 恢复父级 chain 的 Trigger
            TriggerContext.setCurrentTrigger(prev);
        }
    }

    public void executeNode(Node node, Trigger trigger) {
        try {
            EXECUTION_THREAD_LOCAL.set(this);
            ChainState chainState = getState();

            // 当前处于挂起状态
            if (chainState.getStatus() == ChainStatus.SUSPEND) {
                updateStateSafely(state -> {
                    chainState.addSuspendNodeId(node.getId());
                    return EnumSet.of(ChainStateField.SUSPEND_NODE_IDS);
                });
                return;
            }
            // 处于非运行状态，比如错误状态
            else if (chainState.getStatus() != ChainStatus.RUNNING) {
                return;
            }

            String triggerEdgeId = trigger.getEdgeId();
            if (shouldSkipNode(node, triggerEdgeId)) {
                return;
            }

            Map<String, Object> nodeResult = null;
            Throwable error = null;
            try {
                NodeState nodeState = getNodeState(node.id);

                // 如果节点状态不是运行中，则更新为运行中
                // 目前只有 Loop 节点会处于 Running 状态，因为它会多次触发
                if (nodeState.getStatus() != NodeStatus.RUNNING) {
                    updateNodeStateSafely(node.id, s -> {
                        s.setStatus(NodeStatus.RUNNING);
                        s.recordExecute(triggerEdgeId);
                        return EnumSet.of(NodeStateField.EXECUTE_COUNT, NodeStateField.EXECUTE_EDGE_IDS, NodeStateField.STATUS);
                    });
                    TriggerType type = trigger.getType();
                    notifyEvent(new NodeStartEvent(this, node));
                }
                // 只需记录执行次数
                else {
                    updateNodeStateSafely(node.id, s -> {
                        s.recordExecute(triggerEdgeId);
                        return EnumSet.of(NodeStateField.EXECUTE_COUNT, NodeStateField.EXECUTE_EDGE_IDS);
                    });
                }

                updateStateSafely(state -> {
                    state.addTriggerNodeId(node.id);
                    return EnumSet.of(ChainStateField.TRIGGER_NODE_IDS);
                });

                nodeResult = node.execute(this);
            } catch (Throwable throwable) {
                log.error("Node execute error", throwable);
                error = throwable;
            }
            handleNodeResult(node, nodeResult, triggerEdgeId, error);
        } finally {
            finishTriggerExecution();
            EXECUTION_THREAD_LOCAL.remove();
        }
    }

    public NodeState getNodeState(String nodeId) {
        return getNodeState(this.stateInstanceId, nodeId);
    }

    public NodeState getNodeState(String stateInstanceId, String nodeId) {
        return nodeStateRepository.load(stateInstanceId, nodeId);
    }

    public <T> T executeWithLock(String instanceId, long timeout, TimeUnit unit, Supplier<T> action) {
        try (ChainLock lock = chainStateRepository.getLock(instanceId, timeout, unit)) {
            if (!lock.isAcquired()) {
                throw new ChainLockTimeoutException("Failed to acquire lock for instance: " + instanceId);
            }
            return action.get();
        }
    }

    private boolean shouldSkipNode(Node node, String edgeId) {
        return executeWithLock(stateInstanceId, 10, TimeUnit.SECONDS, () -> {
            AtomicReference<Boolean> joinExecutionClaimed =
                    new AtomicReference<>(false);
            NodeState newState = updateNodeStateSafely(node.id, s -> {
                s.recordTrigger(edgeId);
                boolean fanInReady = s.acquireFanInExecution();
                joinExecutionClaimed.set(fanInReady && s.isJoinExecuted());
                EnumSet<NodeStateField> fields = EnumSet.of(
                        NodeStateField.TRIGGER_COUNT,
                        NodeStateField.TRIGGER_EDGE_IDS
                );
                if (fanInReady) {
                    fields.add(NodeStateField.JOIN_EXECUTED);
                }
                return fields;
            });

            if (hasUnsettledUpstreamNodes(node)) {
                return true;
            }
            if (newState.getStatus() == NodeStatus.READY
                    && !newState.isUpstreamFullyExecuted()) {
                return true;
            }
            if (newState.isJoinExecuted() && !joinExecutionClaimed.get()) {
                return true;
            }

            NodeCondition condition = node.getCondition();
            if (condition == null) {
                return false;
            }
            Map<String, Object> prevResult = Collections.emptyMap();
            boolean shouldSkipNode = !condition.check(this, newState, prevResult);
            if (shouldSkipNode) {
                updateStateSafely(state -> {
                    state.addUncheckedNodeId(node.id);
                    return EnumSet.of(ChainStateField.UNCHECKED_NODE_IDS);
                });
                assertStrictFanInNotBlockedBySkippedNode(node);
            } else {
                updateStateSafely(state -> {
                    if (state.removeUncheckedNodeId(node.id)) {
                        return EnumSet.of(ChainStateField.UNCHECKED_NODE_IDS);
                    } else {
                        return null;
                    }
                });
            }
            return shouldSkipNode;
        });
    }

    private boolean hasUnsettledUpstreamNodes(Node node) {
        List<Edge> inwardEdges = definition.getInwardEdge(node.getId());
        if (inwardEdges == null || inwardEdges.size() <= 1) {
            return false;
        }
        for (Edge edge : inwardEdges) {
            NodeState upstreamState = nodeStateRepository.load(
                    stateInstanceId, edge.getSource());
            NodeStatus status = upstreamState.getStatus();
            if (status != NodeStatus.SUCCEEDED
                    && status != NodeStatus.SKIPPED
                    && status != NodeStatus.FAILED) {
                return true;
            }
        }
        return false;
    }


    private void handleNodeResult(Node node, Map<String, Object> prevNodeResult, String triggerEdgeId, Throwable error) {
        ChainStatus finalChainStatus = null;
        NodeStatus finalNodeStatus = null;
        try {
            if (error == null) {
                // 更新 state 数据
                updateStateSafely(state -> {
                    EnumSet<ChainStateField> fields = EnumSet.of(ChainStateField.EXECUTE_RESULT);
                    state.setExecuteResult(prevNodeResult);

                    if (prevNodeResult != null && !prevNodeResult.isEmpty()) {
                        prevNodeResult.forEach((k, v) -> {
                            if (v != null) {
                                state.getMemory().put(node.getId() + "." + k, v);
                            }
                        });
                        fields.add(ChainStateField.MEMORY);
                    }

                    return fields;
                });

                if (node.isRetryEnable() && node.isResetRetryCountAfterNormal()) {
                    updateNodeStateSafely(node.id, state -> {
                        state.setRetryCount(0);
                        return EnumSet.of(NodeStateField.RETRY_COUNT);
                    });
                }

                finalNodeStatus = prevNodeResult == null ? null : (NodeStatus) prevNodeResult.get(ChainConsts.NODE_STATE_STATUS_KEY);

                // Downstream fan-in checks the upstream node state. Mark this
                // node complete before scheduling so the last branch is visible
                // to the barrier instead of still appearing RUNNING.
                if (finalNodeStatus == null) {
                    finalNodeStatus = NodeStatus.SUCCEEDED;
                    updateNodeStateSafely(node.id, state -> {
                        state.setStatus(NodeStatus.SUCCEEDED);
                        return EnumSet.of(NodeStateField.STATUS);
                    });
                }

                // 不调度下一个节点，由 node 自行调度，比如 Loop 循环
                Boolean scheduleNextNodeDisabled = prevNodeResult == null ? null : (Boolean) prevNodeResult.get(ChainConsts.SCHEDULE_NEXT_NODE_DISABLED_KEY);
                if (scheduleNextNodeDisabled != null && scheduleNextNodeDisabled) {
                    return;
                }

                // 结束节点
                finalChainStatus = prevNodeResult != null ? (ChainStatus) prevNodeResult.get(ChainConsts.CHAIN_STATE_STATUS_KEY) : null;
                if (finalChainStatus != null && finalChainStatus.isTerminal()) {
                    return;
                }

                // 调度下一个节点
                scheduleNextForNode(node, prevNodeResult, triggerEdgeId);
            } else {
                // 挂起
                if (error instanceof ChainSuspendException) {
                    updateNodeStateSafely(node.id, s -> {
                        s.setStatus(NodeStatus.SUSPEND);
                        return EnumSet.of(NodeStateField.STATUS);
                    });

                    updateStateSafely(s -> {
                        s.addSuspendNodeId(node.getId());
                        s.addSuspendForParameters(((ChainSuspendException) error).getSuspendParameters());
                        return EnumSet.of(ChainStateField.SUSPEND_NODE_IDS, ChainStateField.SUSPEND_FOR_PARAMETERS);
                    });

                    finalNodeStatus = NodeStatus.SUSPEND;
                    finalChainStatus = ChainStatus.SUSPEND;
                }
                // 失败
                else {
                    NodeState newState = updateNodeStateSafely(node.getId(), s -> {
                        s.setStatus(NodeStatus.ERROR);
                        s.setError(new ExceptionSummary(error));
                        return EnumSet.of(NodeStateField.ERROR, NodeStateField.STATUS);
                    });

                    eventManager.notifyNodeError(error, node, prevNodeResult, this);

                    if (node.isRetryEnable()
                            && node.getMaxRetryCount() > 0
                            && newState.getRetryCount() < node.getMaxRetryCount()) {

                        updateNodeStateSafely(node.getId(), s -> {
                            s.setRetryCount(s.getRetryCount() + 1);
                            return EnumSet.of(NodeStateField.RETRY_COUNT);
                        });

                        scheduleNode(node, triggerEdgeId, TriggerType.RETRY, node.getRetryIntervalMs());
                    } else {
                        // close https://gitee.com/tinyflow-ai/tinyflow-java/issues/IEZAK0
                        if (node.getFailureStrategy()
                                == NodeFailureStrategy.SKIP_AND_CONTINUE) {
                            Map<String, Object> skippedResult =
                                    handleSkippedNode(node, error, triggerEdgeId);
                            finalNodeStatus = NodeStatus.SKIPPED;
                            updateNodeStateSafely(node.id, state -> {
                                state.setStatus(NodeStatus.SKIPPED);
                                return EnumSet.of(NodeStateField.STATUS);
                            });
                            scheduleNextForNode(node, skippedResult, triggerEdgeId);
                        } else {
                            finalNodeStatus = NodeStatus.FAILED;
                            finalChainStatus = handleNodeError(node.id, error);
                        }
                    }
                }
            }
        } catch (Exception e) {
            // 在 scheduleNextForNode 执行时， js 判断等可能会出错。
            finalNodeStatus = NodeStatus.FAILED;
            finalChainStatus = handleNodeError(node.id, e);
        } finally {
            // 如果当前的工作流正在执行中，则不发送 NodeEndEvent 事件
            if (finalNodeStatus != NodeStatus.RUNNING) {
                NodeStatus nodeStatus = finalNodeStatus == null ? NodeStatus.SUCCEEDED : finalNodeStatus;
                updateNodeStateSafely(node.id, state -> {
                    state.setStatus(nodeStatus);
                    return EnumSet.of(NodeStateField.STATUS);
                });
                notifyEvent(new NodeEndEvent(this, node, prevNodeResult, error));
            }

            if (finalChainStatus != null) {
                setStatusAndNotifyEvent(finalChainStatus);

                // chain 执行结束
                if (finalChainStatus.isTerminal()) {
                    eventManager.notifyEvent(new ChainEndEvent(this), this);

                    // 执行结束，但是未执行成功，失败和取消等
                    // 更新父级链的状态
                    if (!finalChainStatus.isSuccess()) {
                        ChainState currentState = getState();
                        ChainStatus currentStatus = finalChainStatus;
                        while (currentState != null && StringUtil.hasText(currentState.getParentInstanceId())) {
                            updateStateSafely(currentState.getParentInstanceId(), state -> {
                                state.setStatus(currentStatus);
                                return EnumSet.of(ChainStateField.STATUS);
                            });
                            setStatusAndNotifyEvent(currentState.getParentInstanceId(), currentStatus);
                            currentState = getState(currentState.getParentInstanceId());
                        }
                    }
                }
            }
        }
    }

    /**
     * 为指定节点调度下一次执行
     *
     * @param node      要调度的节点
     * @param result    节点执行结果
     * @param byEdigeId 触发边的ID
     */
    private void scheduleNextForNode(Node node, Map<String, Object> result, String byEdigeId) {
        // 如果节点不支持循环，则直接调度向外的节点
        if (!node.isLoopEnable()) {
            scheduleOutwardNodes(node, result);
            return;
        }

        NodeState nodeState = getNodeState(node.getId());
        // 如果达到最大循环次数限制，则调度向外的节点
        if (node.getMaxLoopCount() > 0 && nodeState.getLoopCount() >= node.getMaxLoopCount()) {
            scheduleOutwardNodes(node, result);
            return;
        }

        // 检查循环中断条件，如果满足则调度向外的节点
        NodeCondition breakCondition = node.getLoopBreakCondition();
        if (breakCondition != null && breakCondition.check(this, nodeState, result)) {
            scheduleOutwardNodes(node, result);
            return;
        }

        // 增加循环计数并重新调度当前节点
        updateNodeStateSafely(node.getId(), s -> {
            s.setLoopCount(s.getLoopCount() + 1);
            return EnumSet.of(NodeStateField.LOOP_COUNT);
        });

        scheduleNode(node, byEdigeId, TriggerType.LOOP, node.getLoopIntervalMs());
    }


    private void scheduleOutwardNodes(Node node, Map<String, Object> result) {
        List<Edge> edges = definition.getOutwardEdge(node.getId());
        if (!CollectionUtil.hasItems(edges)) {
            // 当前节点没有向外的边，则调度父节点（自动回归父节点） 用在 Loop 循环等场景
            if (StringUtil.hasText(node.getParentId())) {
                Node parent = definition.getNodeById(node.getParentId());
                scheduleNode(parent, null, TriggerType.PARENT, 0L);
            }
            return;
        }

        // 检查所有向外的边是不是同一个父节点
        boolean allNotSameParent = false;
        boolean scheduleSuccess = false;
        for (Edge edge : edges) {
            Node nextNode = definition.getNodeById(edge.getTarget());
            if (nextNode == null) {
                throw new ChainException("Invalid edge target: " + edge.getTarget());
            }

            // 如果存在不同父节点的边，则跳过, 比如 Loop 节点可能只有子节点，没有后续的节点
            if (!isSameParent(node, nextNode)) {
                allNotSameParent = true;
                continue;
            }

            allNotSameParent = false;
            EdgeCondition edgeCondition = edge.getCondition();
            if (edgeCondition == null) {
                scheduleNode(nextNode, edge.getId(), TriggerType.NEXT, 0L);
                scheduleSuccess = true;
                continue;
            }

            if (edgeCondition.check(this, edge, result)) {
                updateStateSafely(state -> {
                    if (state.removeUncheckedEdgeId(edge.getId())) {
                        return EnumSet.of(ChainStateField.UNCHECKED_EDGE_IDS);
                    } else {
                        return null;
                    }
                });
                scheduleNode(nextNode, edge.getId(), TriggerType.NEXT, 0L);
                scheduleSuccess = true;
            } else {
                updateStateSafely(state -> {
                    state.addUncheckedEdgeId(edge.getId());
                    return EnumSet.of(ChainStateField.UNCHECKED_EDGE_IDS);
                });
                resolveUnreachableNode(nextNode, new HashSet<String>());
                eventManager.notifyEvent(new EdgeConditionCheckFailedEvent(this, edge, node, result), this);
            }
        }

        // 如果所有向外的边都不满足条件，则调度父节点（自动回归父节点） 用在 Loop 循环嵌套等场景（Loop 下的第一个节点是 Loop）
        if (allNotSameParent && !scheduleSuccess) {
            if (StringUtil.hasText(node.getParentId())) {
                Node parent = definition.getNodeById(node.getParentId());
                scheduleNode(parent, null, TriggerType.PARENT, 0L);
            }
        }
    }

    /**
     * 判断两个节点是否具有相同的父节点
     *
     * @param node 第一个节点
     * @param next 第二个节点
     * @return 如果两个节点的父节点ID相同则返回true，否则返回false
     */
    private boolean isSameParent(Node node, Node next) {
        // 如果两个节点的父节点ID都为空或空白，则认为是相同父节点
        if (StringUtil.noText(node.getParentId()) && StringUtil.noText(next.getParentId())) {
            return true;
        }

        // 比较两个节点的父节点ID是否相等
        return node.getParentId() != null && node.getParentId().equals(next.getParentId());
    }

    private void assertStrictFanInNotBlockedBySkippedNode(Node node) {
        List<Edge> outwardEdges = definition.getOutwardEdge(node.getId());
        if (outwardEdges == null) {
            return;
        }
        for (Edge edge : outwardEdges) {
            if (definition.getInwardEdge(edge.getTarget()).size() > 1) {
                throw new ChainException("Strict fan-in cannot continue: node '"
                        + node.getId() + "' was skipped before required edge '"
                        + edge.getId() + "'.");
            }
        }
    }

    private void resolveUnreachableNode(Node target, Set<String> visited) {
        if (target == null || !visited.add(target.getId())) {
            return;
        }
        List<Edge> inwardEdges = definition.getInwardEdge(target.getId());
        if (inwardEdges == null || inwardEdges.isEmpty()) {
            return;
        }
        ChainState state = getState();
        List<String> scheduledEdgeIds = state == null
                ? Collections.emptyList() : state.getTriggerEdgeIds();
        List<String> uncheckedEdgeIds = state == null
                ? Collections.emptyList() : state.getUncheckedEdgeIds();
        boolean allResolved = inwardEdges.stream().allMatch(edge ->
                (scheduledEdgeIds != null && scheduledEdgeIds.contains(edge.getId()))
                        || (uncheckedEdgeIds != null
                        && uncheckedEdgeIds.contains(edge.getId())));
        if (!allResolved) {
            return;
        }
        boolean hasActiveInboundEdge = inwardEdges.stream()
                .map(Edge::getId)
                .anyMatch(edgeId -> scheduledEdgeIds != null
                        && scheduledEdgeIds.contains(edgeId));
        if (hasActiveInboundEdge) {
            scheduleNode(target, null, TriggerType.NEXT, 0L);
            return;
        }

        AtomicReference<Boolean> skipped = new AtomicReference<>(false);
        updateNodeStateSafely(target.getId(), nodeState -> {
            if (nodeState.getStatus() == NodeStatus.SKIPPED
                    || nodeState.getStatus() == NodeStatus.SUCCEEDED
                    || nodeState.getStatus() == NodeStatus.RUNNING) {
                return null;
            }
            nodeState.setStatus(NodeStatus.SKIPPED);
            skipped.set(true);
            return EnumSet.of(NodeStateField.STATUS);
        });
        if (!skipped.get()) {
            return;
        }

        List<Edge> outwardEdges = definition.getOutwardEdge(target.getId());
        if (outwardEdges == null) {
            return;
        }
        for (Edge edge : outwardEdges) {
            updateStateSafely(chainState -> {
                if (chainState.getTriggerEdgeIds() != null
                        && chainState.getTriggerEdgeIds().contains(edge.getId())) {
                    return null;
                }
                chainState.addUncheckedEdgeId(edge.getId());
                return EnumSet.of(ChainStateField.UNCHECKED_EDGE_IDS);
            });
            resolveUnreachableNode(
                    definition.getNodeById(edge.getTarget()), visited);
        }
    }


    public void scheduleNode(Node node, String edgeId, TriggerType type, long delayMs) {
        updateStateSafely(state -> {
            if (state.getStatus() != ChainStatus.RUNNING) {
                return null;
            }
            state.incrementActiveTriggerCount();
            return EnumSet.of(ChainStateField.ACTIVE_TRIGGER_COUNT);
        });

        Trigger trigger = new Trigger();
        trigger.setStateInstanceId(stateInstanceId);
        trigger.setEdgeId(edgeId);
        trigger.setNodeId(node.getId());
        trigger.setType(type);
        trigger.setTriggerAt(System.currentTimeMillis() + delayMs);

        if (edgeId != null) {
            updateStateSafely(state -> {
                state.addTriggerEdgeId(edgeId);
                return EnumSet.of(ChainStateField.TRIGGER_EDGE_IDS);
            });

            eventManager.notifyEvent(new EdgeTriggerEvent(this, trigger), this);
        }

        getTriggerScheduler().schedule(trigger);
    }

    private void finishTriggerExecution() {
        AtomicReference<ChainStatus> before = new AtomicReference<>();
        AtomicReference<Boolean> completed = new AtomicReference<>(false);
        updateStateSafely(state -> {
            int remaining = state.decrementActiveTriggerCount();
            EnumSet<ChainStateField> fields = EnumSet.of(
                    ChainStateField.ACTIVE_TRIGGER_COUNT);
            if (remaining == 0 && state.getStatus() == ChainStatus.RUNNING) {
                before.set(state.getStatus());
                state.setExecuteResult(buildNoActiveBranchResult(state));
                state.setStatus(ChainStatus.SUCCEEDED);
                fields.add(ChainStateField.EXECUTE_RESULT);
                fields.add(ChainStateField.STATUS);
                completed.set(true);
            }
            return fields;
        });

        if (completed.get()) {
            notifyEvent(new ChainStatusChangeEvent(
                    this, ChainStatus.SUCCEEDED, before.get()));
            eventManager.notifyEvent(new ChainEndEvent(this), this);
        }
    }

    private Map<String, Object> buildNoActiveBranchResult(ChainState state) {
        List<Map<String, Object>> skippedEdges = new ArrayList<>();
        List<String> uncheckedEdgeIds = state.getUncheckedEdgeIds();
        if (uncheckedEdgeIds != null) {
            for (String edgeId : uncheckedEdgeIds) {
                Edge edge = definition.getEdgeById(edgeId);
                if (edge == null) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("edgeId", edge.getId());
                item.put("sourceNodeId", edge.getSource());
                item.put("targetNodeId", edge.getTarget());
                if (edge.getCondition() instanceof JsCodeCondition) {
                    item.put("condition",
                            ((JsCodeCondition) edge.getCondition()).getCode());
                }
                item.put("matched", false);
                skippedEdges.add(item);
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("skipped", true);
        result.put("reason", "NO_ACTIVE_BRANCH");
        result.put("skippedEdges", skippedEdges);
        return result;
    }


    private ChainStatus handleNodeError(String nodeId, Throwable throwable) {
        updateNodeStateSafely(nodeId, s -> {
            s.setStatus(NodeStatus.FAILED);
            s.setError(new ExceptionSummary(throwable));
            return EnumSet.of(NodeStateField.ERROR, NodeStateField.STATUS);
        });

        updateStateSafely(state -> {
            state.setError(new ExceptionSummary(throwable));
            return EnumSet.of(ChainStateField.ERROR);
        });

        setStatusAndNotifyEvent(ChainStatus.FAILED);
        eventManager.notifyChainError(throwable, this);
        return ChainStatus.FAILED;
    }

    private Map<String, Object> handleSkippedNode(
            Node node, Throwable throwable, String triggerEdgeId) {
        String message = throwable == null ? "unknown error" : throwable.getMessage();
        if (message == null || message.trim().isEmpty()) {
            message = throwable.getClass().getSimpleName();
        }
        final String errorMessage = message;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put(ChainConsts.NODE_STATE_STATUS_KEY, NodeStatus.SKIPPED);
        result.put("error", errorMessage);
        result.put("skippedNodeId", node.getId());

        updateStateSafely(state -> {
            state.setExecuteResult(result);
            state.getMemory().put(node.getId() + ".error", errorMessage);
            state.getMemory().put(node.getId() + ".skipped", true);
            return EnumSet.of(ChainStateField.EXECUTE_RESULT, ChainStateField.MEMORY);
        });
        return result;
    }

    public void suspend() {
        setStatusAndNotifyEvent(ChainStatus.SUSPEND);
    }

    public void suspend(Node node) {
        updateStateSafely(state -> {
            state.addSuspendNodeId(node.getId());
            return EnumSet.of(ChainStateField.SUSPEND_NODE_IDS);
        });
        setStatusAndNotifyEvent(ChainStatus.SUSPEND);
    }


    public void resume(Map<String, Object> variables, Map<String, Object> environment) {
        ChainState newState = updateStateSafely(state -> {
            Set<ChainStateField> updateFields = new HashSet<>();
            if (variables != null) {
                state.getMemory().putAll(variables);
                updateFields.add(ChainStateField.MEMORY);
            }

            if (environment != null) {
                state.addEnvironment(environment);
                updateFields.add(ChainStateField.ENVIRONMENT);
            }
            return updateFields.isEmpty() ? null : EnumSet.copyOf(updateFields);
        });

        notifyEvent(new ChainResumeEvent(this, variables));
        setStatusAndNotifyEvent(ChainStatus.RUNNING);

        Set<String> suspendNodeIds = newState.getSuspendNodeIds();
        if (suspendNodeIds != null && !suspendNodeIds.isEmpty()) {
            // 移除 suspend 状态，方便二次 suspend 时，不带有旧数据
            updateStateSafely(state -> {
                state.setSuspendNodeIds(null);
                state.setSuspendForParameters(null);
                return EnumSet.of(ChainStateField.SUSPEND_NODE_IDS, ChainStateField.SUSPEND_FOR_PARAMETERS);
            });

            for (String id : suspendNodeIds) {
                Node node = definition.getNodeById(id);
                if (node == null) {
                    throw new ChainException("Node not found: " + id);
                }
                scheduleNode(node, null, TriggerType.RESUME, 0L);
            }
        }
    }

    public void resume() {
        resume(Collections.emptyMap(), Collections.emptyMap());
    }

    public void output(Node node, Object response) {
        eventManager.notifyOutput(this, node, response);
    }


    public EventManager getEventManager() {
        return eventManager;
    }

    public void setEventManager(EventManager eventManager) {
        this.eventManager = eventManager;
    }

    public ChainStateRepository getChainStateRepository() {
        return chainStateRepository;
    }

    public void setChainStateRepository(ChainStateRepository chainStateRepository) {
        this.chainStateRepository = chainStateRepository;
    }

    public long getStateUpdateTimeoutMs() {
        return stateUpdateTimeoutMs;
    }

    public void setStateUpdateTimeoutMs(long stateUpdateTimeoutMs) {
        this.stateUpdateTimeoutMs = stateUpdateTimeoutMs;
    }

    public long getStateUpdateMaxRetryDelayMs() {
        return stateUpdateMaxRetryDelayMs;
    }

    public void setStateUpdateMaxRetryDelayMs(long stateUpdateMaxRetryDelayMs) {
        this.stateUpdateMaxRetryDelayMs = stateUpdateMaxRetryDelayMs;
    }

    public ChainDefinition getDefinition() {
        return definition;
    }

    public TriggerScheduler getTriggerScheduler() {
        if (this.triggerScheduler == null) {
            this.triggerScheduler = ChainRuntime.triggerScheduler();
        }
        return triggerScheduler;
    }

    public void setTriggerScheduler(TriggerScheduler triggerScheduler) {
        this.triggerScheduler = triggerScheduler;
    }

    public NodeStateRepository getNodeStateRepository() {
        return nodeStateRepository;
    }

    public void setNodeStateRepository(NodeStateRepository nodeStateRepository) {
        this.nodeStateRepository = nodeStateRepository;
    }

    public String getStateInstanceId() {
        return stateInstanceId;
    }

    public ChainState getState() {
        return chainStateRepository.load(stateInstanceId);
    }

    public ChainState getState(String stateInstanceId) {
        return chainStateRepository.load(stateInstanceId);
    }

    public void setStateInstanceId(String stateInstanceId) {
        this.stateInstanceId = stateInstanceId;
    }
}
