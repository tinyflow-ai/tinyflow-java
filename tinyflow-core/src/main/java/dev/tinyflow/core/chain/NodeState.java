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

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

public class NodeState implements Serializable {

    private String nodeId;
    private String chainInstanceId;

    protected ConcurrentHashMap<String, Object> memory = new ConcurrentHashMap<>();
    protected NodeStatus status = NodeStatus.READY;

    private int retryCount = 0;
    private int loopCount = 0;

    private AtomicInteger triggerCount = new AtomicInteger(0);
    // 触发边可能由多个异步节点线程追加，使用同步列表避免 ArrayList 并发扩容和写入丢失。
    private List<String> triggerEdgeIds = Collections.synchronizedList(new ArrayList<String>());
    // Edges received for the current join activation. Historical triggerEdgeIds
    // is intentionally retained for diagnostics, while this list is consumed
    // once all inbound edges have arrived.
    private List<String> pendingTriggerEdgeIds = Collections.synchronizedList(new ArrayList<String>());

    private AtomicInteger executeCount = new AtomicInteger(0);
    private List<String> executeEdgeIds = Collections.synchronizedList(new ArrayList<String>());

    ExceptionSummary error;

    private long version;

    public NodeState() {
    }

    public String getNodeId() {
        return nodeId;
    }

    public void setNodeId(String nodeId) {
        this.nodeId = nodeId;
    }

    public String getChainInstanceId() {
        return chainInstanceId;
    }

    public void setChainInstanceId(String chainInstanceId) {
        this.chainInstanceId = chainInstanceId;
    }

    public ConcurrentHashMap<String, Object> getMemory() {
        return memory;
    }

    public void setMemory(ConcurrentHashMap<String, Object> memory) {
        this.memory = memory;
    }

    public void addMemory(String key, Object value) {
        memory.put(key, value);
    }

    public <T> T getMemoryOrDefault(String key, T defaultValue) {
        Object value = memory.get(key);
        if (value == null) {
            return defaultValue;
        }
        //noinspection unchecked
        return (T) value;
    }

    public NodeStatus getStatus() {
        return status;
    }

    public int getRetryCount() {
        return retryCount;
    }

    public void setRetryCount(int retryCount) {
        this.retryCount = retryCount;
    }

    public int getLoopCount() {
        return loopCount;
    }

    public void setLoopCount(int loopCount) {
        this.loopCount = loopCount;
    }

    public AtomicInteger getTriggerCount() {
        return triggerCount;
    }

    public void setTriggerCount(AtomicInteger triggerCount) {
        this.triggerCount = triggerCount;
    }

    public List<String> getTriggerEdgeIds() {
        return triggerEdgeIds;
    }

    public void setTriggerEdgeIds(List<String> triggerEdgeIds) {
        this.triggerEdgeIds = Collections.synchronizedList(new ArrayList<String>(
                triggerEdgeIds == null ? Collections.<String>emptyList() : triggerEdgeIds));
    }

    public List<String> getPendingTriggerEdgeIds() {
        if (pendingTriggerEdgeIds == null) {
            pendingTriggerEdgeIds = Collections.synchronizedList(new ArrayList<String>());
        }
        return pendingTriggerEdgeIds;
    }

    public void setPendingTriggerEdgeIds(List<String> pendingTriggerEdgeIds) {
        this.pendingTriggerEdgeIds = Collections.synchronizedList(new ArrayList<String>(
                pendingTriggerEdgeIds == null ? Collections.<String>emptyList() : pendingTriggerEdgeIds));
    }

    public void clearPendingTriggerEdgeIds() {
        if (pendingTriggerEdgeIds == null) {
            pendingTriggerEdgeIds = Collections.synchronizedList(new ArrayList<String>());
        }
        synchronized (pendingTriggerEdgeIds) {
            pendingTriggerEdgeIds.clear();
        }
    }

    public AtomicInteger getExecuteCount() {
        return executeCount;
    }

    public void setExecuteCount(AtomicInteger executeCount) {
        this.executeCount = executeCount;
    }

    public List<String> getExecuteEdgeIds() {
        return executeEdgeIds;
    }

    public void setExecuteEdgeIds(List<String> executeEdgeIds) {
        this.executeEdgeIds = Collections.synchronizedList(new ArrayList<String>(
                executeEdgeIds == null ? Collections.<String>emptyList() : executeEdgeIds));
    }

    public ExceptionSummary getError() {
        return error;
    }

    public void setError(ExceptionSummary error) {
        this.error = error;
    }

    public long getVersion() {
        return version;
    }

    public void setVersion(long version) {
        this.version = version;
    }

    public boolean isUpstreamFullyExecuted() {
        ChainDefinition definition = Chain.currentChain().getDefinition();
        List<Edge> inwardEdges = definition.getInwardEdge(nodeId);
        if (inwardEdges == null || inwardEdges.isEmpty()) {
            return true;
        }

        List<String> shouldBeTriggerIds = inwardEdges.stream().map(Edge::getId).collect(Collectors.toList());
        if (this.pendingTriggerEdgeIds == null) {
            this.pendingTriggerEdgeIds = Collections.synchronizedList(new ArrayList<String>());
        }
        List<String> triggerEdgeIds = this.pendingTriggerEdgeIds;
        // size 与 contains 必须基于同一份快照，避免判断过程中另一个线程正在追加边 ID。
        synchronized (triggerEdgeIds) {
            return triggerEdgeIds.size() >= shouldBeTriggerIds.size()
                    && shouldBeTriggerIds.stream().allMatch(triggerEdgeIds::contains);
        }
    }

    public void recordTrigger(String fromEdgeId) {
        triggerCount.incrementAndGet();
        if (fromEdgeId == null) {
            fromEdgeId = "none";
        }
        if (triggerEdgeIds == null) {
            triggerEdgeIds = Collections.synchronizedList(new ArrayList<String>());
        }
        if (pendingTriggerEdgeIds == null) {
            pendingTriggerEdgeIds = Collections.synchronizedList(new ArrayList<String>());
        }
        triggerEdgeIds.add(fromEdgeId);
        pendingTriggerEdgeIds.add(fromEdgeId);
    }

    public void recordExecute(String fromEdgeId) {
        executeCount.incrementAndGet();
        if (fromEdgeId == null) {
            fromEdgeId = "none";
        }
        executeEdgeIds.add(fromEdgeId);
    }

    public void setStatus(NodeStatus status) {
        this.status = status;
    }

    public String getLastExecuteEdgeId() {
        if (!executeEdgeIds.isEmpty()) {
            return executeEdgeIds.get(executeEdgeIds.size() - 1);
        }
        return null;
    }
}
