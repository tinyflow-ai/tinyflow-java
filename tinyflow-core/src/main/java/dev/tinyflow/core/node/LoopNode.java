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
package dev.tinyflow.core.node;


import dev.tinyflow.core.chain.*;
import dev.tinyflow.core.chain.repository.ChainStateField;
import dev.tinyflow.core.chain.repository.NodeStateField;
import dev.tinyflow.core.chain.runtime.Trigger;
import dev.tinyflow.core.chain.runtime.TriggerContext;
import dev.tinyflow.core.chain.runtime.TriggerType;
import dev.tinyflow.core.util.IterableUtil;
import dev.tinyflow.core.util.Maps;
import dev.tinyflow.core.util.StringUtil;

import java.io.Serializable;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** 循环节点，按循环变量多次调度其子流程并维护父子实例关系。 */
public class LoopNode extends BaseNode {

    private Parameter loopVar;

    public Parameter getLoopVar() {
        return loopVar;
    }

    public void setLoopVar(Parameter loopVar) {
        this.loopVar = loopVar;
    }

    @Override
    public Map<String, Object> execute(Chain chain) {
        Trigger prevTrigger = TriggerContext.getCurrentTrigger();
        Deque<LoopContext> loopStack = getOrCreateLoopStack(chain);

        LoopContext loopContext;

        // 判断是否是首次进入该 LoopNode（即不是由子节点返回）
        TriggerType triggerType = prevTrigger.getType();
        boolean isFirstEntry = triggerType != TriggerType.PARENT && triggerType != TriggerType.SELF;

        if (isFirstEntry) {
            // 首次触发：创建新的 LoopContext 并压入堆栈
            loopContext = new LoopContext();
            loopContext.currentIndex = 0;
            loopContext.subResult = new HashMap<>();
            // 保存原始触发上下文（用于循环结束后恢复）
            loopStack.offerLast(loopContext);

            chain.updateNodeStateSafely(this.id, state -> {
                state.getMemory().put(buildLoopStackId(), loopStack);
                return EnumSet.of(NodeStateField.MEMORY);
            });

            if (loopStack.size() > 1) {
                // 不执行，等等其他节点唤起
                return Maps.of(ChainConsts.SCHEDULE_NEXT_NODE_DISABLED_KEY, true)
                        .set(ChainConsts.NODE_STATE_STATUS_KEY, NodeStatus.RUNNING);
            }
        }
        // 由子节点返回：从堆栈低部获取当前循环上下文
        else {
            // 循环已经结束（栈为空）时收到迟到的子节点回调：直接忽略，
            // 避免整个工作流因 "Loop stack is empty" 异常而失败。
            if (loopStack.isEmpty()) {
                return Maps.of(ChainConsts.SCHEDULE_NEXT_NODE_DISABLED_KEY, true);
            }
            loopContext = loopStack.peekFirst();

            // 循环体可能存在多个终点分支：本轮必须等待所有分支都返回后，才进入下一轮。
            if (loopContext.remainingReturns > 0) {
                loopContext.remainingReturns--;
                if (loopContext.remainingReturns > 0) {
                    persistLoopStack(chain, loopStack);
                    return Maps.of(ChainConsts.SCHEDULE_NEXT_NODE_DISABLED_KEY, true)
                            .set(ChainConsts.NODE_STATE_STATUS_KEY, NodeStatus.RUNNING);
                }
            }
        }


//       LoopContext loopContext = getLoopContext(prevTrigger, chain);
//        int triggerLoopIndex = getTriggerLoopIndex(prevTrigger);
//
//        if (loopContext.currentIndex != triggerLoopIndex) {
//            // 不执行，子流程有分叉，已经被其他的分叉节点触发了
//            return Maps.of(ChainConsts.SCHEDULE_NEXT_NODE_DISABLED_KEY, true)
//                    .set(ChainConsts.NODE_STATE_STATUS_KEY, NodeStatus.RUNNING);
//        }

        Map<String, Object> loopVars = chain.getState().resolveParameters(this, Collections.singletonList(loopVar));
        Object loopValue = loopVars.get(loopVar.getName());

        int shouldLoopCount;
        if (loopValue instanceof Iterable) {
            shouldLoopCount = IterableUtil.size((Iterable<?>) loopValue);
        } else if (loopValue instanceof Number || (loopValue instanceof String && StringUtil.isNumeric(loopValue.toString()))) {
            shouldLoopCount = loopValue instanceof Number ? ((Number) loopValue).intValue() : Integer.parseInt(loopValue.toString().trim());
        } else {
            throw new IllegalArgumentException("loopValue must be Iterable or Number or String, but loopValue is \"" + loopValue + "\"");
        }

        //  不是第一次执行，合并结果到 subResult
        if (loopContext.currentIndex != 0) {
            ChainState subState = chain.getState();
            mergeResult(loopContext.subResult, subState);
        }


        // 执行的次数够了, 恢复父级触发
        if (loopContext.currentIndex >= shouldLoopCount) {
            loopStack.pollFirst();    // 移除最顶部部的 LoopContext
            chain.updateNodeStateSafely(this.id, state -> {
                ConcurrentHashMap<String, Object> memory = state.getMemory();
                memory.put(buildLoopStackId(), loopStack);
                memory.remove(this.id + ".index");
                memory.remove(this.id + ".loopItem");
                return EnumSet.of(NodeStateField.MEMORY);
            });
            if (!loopStack.isEmpty()) {
                chain.scheduleNode(this, null, TriggerType.SELF, 0);
            }
            return loopContext.subResult;
        }

        int loopIndex = loopContext.currentIndex;
        loopContext.currentIndex++;

        // 计算本轮循环体的终点分支数量，并先持久化再调度子节点，
        // 保证子节点回调时能够正确计数。
        loopContext.expectedReturns = countLoopBodyTerminals(chain.getDefinition());
        loopContext.remainingReturns = loopContext.expectedReturns;
        persistLoopStack(chain, loopStack);


        if (loopValue instanceof Iterable) {
            Object loopItem = IterableUtil.get((Iterable<?>) loopValue, loopIndex);
            executeLoopChain(chain, loopContext, loopItem);
        } else if (loopValue instanceof Number || (loopValue instanceof String && StringUtil.isNumeric(loopValue.toString()))) {
            executeLoopChain(chain, loopContext, loopIndex);
        } else {
            throw new IllegalArgumentException("loopValue must be Iterable or Number or String, but loopValue is \"" + loopValue + "\"");
        }

        // 禁用调度下个节点
        return Maps.of(ChainConsts.SCHEDULE_NEXT_NODE_DISABLED_KEY, true)
                .set(ChainConsts.NODE_STATE_STATUS_KEY, NodeStatus.RUNNING);
    }


    /**
     * 获取或创建当前节点的 LoopContext 堆栈（每个 LoopNode 实例独立）
     */
    @SuppressWarnings("unchecked")
    private Deque<LoopContext> getOrCreateLoopStack(Chain chain) {
        NodeState nodeState = chain.getNodeState(this.id);
        String key = buildLoopStackId();
        Object stackObj = nodeState.getMemory().get(key);
        Deque<LoopContext> stack;
        if (stackObj instanceof Deque) {
            stack = (Deque<LoopContext>) stackObj;
        } else {
            stack = new ArrayDeque<>();
            chain.updateNodeStateSafely(this.id, state -> {
                state.getMemory().put(key, stack);
                return EnumSet.of(NodeStateField.MEMORY);
            });
        }
        return stack;
    }


    /**
     * 持久化循环上下文堆栈。
     */
    private void persistLoopStack(Chain chain, Deque<LoopContext> loopStack) {
        chain.updateNodeStateSafely(this.id, state -> {
            state.getMemory().put(buildLoopStackId(), loopStack);
            return EnumSet.of(NodeStateField.MEMORY);
        });
    }

    /**
     * 统计循环体的“终点分支”数量：从 LoopNode 直接进入可达、且没有指向其它可达循环体节点出边的节点。
     * 只统计可达节点，避免循环体内孤立节点导致循环永远等待。
     */
    private int countLoopBodyTerminals(ChainDefinition definition) {
        Set<String> bodyNodeIds = new HashSet<>();
        for (Node node : definition.getNodes()) {
            if (this.id.equals(node.getParentId())) {
                bodyNodeIds.add(node.getId());
            }
        }
        if (bodyNodeIds.isEmpty()) {
            return 0;
        }

        Set<String> reachable = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        for (Edge edge : definition.getOutwardEdge(this.id)) {
            if (bodyNodeIds.contains(edge.getTarget())) {
                queue.addLast(edge.getTarget());
            }
        }
        while (!queue.isEmpty()) {
            String nodeId = queue.pollFirst();
            if (!reachable.add(nodeId)) {
                continue;
            }
            for (Edge edge : definition.getOutwardEdge(nodeId)) {
                if (bodyNodeIds.contains(edge.getTarget())) {
                    queue.addLast(edge.getTarget());
                }
            }
        }

        int terminals = 0;
        for (String nodeId : reachable) {
            boolean hasBodyOutward = false;
            for (Edge edge : definition.getOutwardEdge(nodeId)) {
                if (reachable.contains(edge.getTarget())) {
                    hasBodyOutward = true;
                    break;
                }
            }
            if (!hasBodyOutward) {
                terminals++;
            }
        }
        return terminals;
    }


    private void executeLoopChain(Chain chain, LoopContext loopContext, Object loopItem) {

        // 每轮循环开始前，重置循环体节点的执行状态。
        // 否则上一轮遗留的 joinExecuted、triggerEdgeIds 等状态会让循环体内的
        // “多分支汇聚”节点在第二轮及以后被 shouldSkipNode 直接跳过，
        // 循环体无法再通过 TriggerType.PARENT 回调 LoopNode，最终 chain 被判定为
        // “没有有效分支继续执行”，而 LoopNode 的节点状态一直停留在 RUNNING。
        resetLoopBodyState(chain);

        chain.updateStateSafely(state -> {
            ConcurrentHashMap<String, Object> memory = state.getMemory();
            memory.put(this.id + ".index", (loopContext.currentIndex - 1));
            memory.put(this.id + ".loopItem", loopItem);
            return EnumSet.of(ChainStateField.MEMORY);
        });


        ChainDefinition definition = chain.getDefinition();
        List<Edge> outwardEdges = definition.getOutwardEdge(this.id);
        for (Edge edge : outwardEdges) {
            Node childNode = definition.getNodeById(edge.getTarget());
            if (childNode.getParentId() != null && childNode.getParentId().equals(this.id)) {
                chain.scheduleNode(childNode, edge.getId(), TriggerType.CHILD, 0);
            }
        }
    }


    /**
     * 重置当前循环体（LoopNode 的直接子节点）的执行状态，保证每轮循环都是一次全新的执行。
     * <p>
     * 只重置直接子节点：嵌套循环的子节点由内层 LoopNode 自己维护，避免破坏内层循环。
     */
    private void resetLoopBodyState(Chain chain) {
        ChainDefinition definition = chain.getDefinition();
        List<Node> bodyNodes = new ArrayList<>();
        Set<String> bodyNodeIds = new HashSet<>();
        for (Node node : definition.getNodes()) {
            if (this.id.equals(node.getParentId())) {
                bodyNodes.add(node);
                bodyNodeIds.add(node.getId());
            }
        }
        if (bodyNodes.isEmpty()) {
            return;
        }

        for (Node bodyNode : bodyNodes) {
            chain.updateNodeStateSafely(bodyNode.getId(), state -> {
                state.setStatus(NodeStatus.READY);
                state.setJoinExecuted(false);
                state.setRetryCount(0);
                state.getTriggerCount().set(0);
                state.getTriggerEdgeIds().clear();
                state.getExecuteCount().set(0);
                state.getExecuteEdgeIds().clear();
                return EnumSet.of(
                        NodeStateField.STATUS,
                        NodeStateField.JOIN_EXECUTED,
                        NodeStateField.RETRY_COUNT,
                        NodeStateField.TRIGGER_COUNT,
                        NodeStateField.TRIGGER_EDGE_IDS,
                        NodeStateField.EXECUTE_COUNT,
                        NodeStateField.EXECUTE_EDGE_IDS
                );
            });
        }

        // chain 级别的“已触发/未命中”边记录是全局累加的，同样需要剔除循环体的边，
        // 否则新一轮的 fan-in 会因为上一轮的边记录而被判定为“上游已全部触发”。
        chain.updateStateSafely(state -> {
            boolean triggerEdgeChanged =
                    removeLoopBodyEdgeIds(definition, state.getTriggerEdgeIds(), bodyNodeIds);
            boolean uncheckedEdgeChanged =
                    removeLoopBodyEdgeIds(definition, state.getUncheckedEdgeIds(), bodyNodeIds);
            if (!triggerEdgeChanged && !uncheckedEdgeChanged) {
                return null;
            }
            EnumSet<ChainStateField> fields = EnumSet.noneOf(ChainStateField.class);
            if (triggerEdgeChanged) {
                fields.add(ChainStateField.TRIGGER_EDGE_IDS);
            }
            if (uncheckedEdgeChanged) {
                fields.add(ChainStateField.UNCHECKED_EDGE_IDS);
            }
            return fields;
        });
    }

    /**
     * 移除循环体相关的边记录：LoopNode 指向循环体的边，以及循环体节点之间的边。
     */
    private boolean removeLoopBodyEdgeIds(ChainDefinition definition,
                                          List<String> edgeIds,
                                          Set<String> bodyNodeIds) {
        if (edgeIds == null || edgeIds.isEmpty()) {
            return false;
        }
        boolean changed = false;
        Iterator<String> iterator = edgeIds.iterator();
        while (iterator.hasNext()) {
            String edgeId = iterator.next();
            Edge edge = definition.getEdgeById(edgeId);
            if (edge == null) {
                continue;
            }
            boolean fromLoopToBody = this.id.equals(edge.getSource())
                    && bodyNodeIds.contains(edge.getTarget());
            boolean insideBody = bodyNodeIds.contains(edge.getSource())
                    && bodyNodeIds.contains(edge.getTarget());
            if (fromLoopToBody || insideBody) {
                iterator.remove();
                changed = true;
            }
        }
        return changed;
    }


    /**
     * 把子流程执行的结果填充到主流程的输出参数中
     *
     * @param toResult 主流程的输出参数
     * @param subState 子流程的
     */
    private void mergeResult(Map<String, Object> toResult, ChainState subState) {
        List<Parameter> outputDefs = getOutputDefs();
        if (outputDefs != null) {
            for (Parameter outputDef : outputDefs) {
                Object value = null;

                //引用
                if (outputDef.getRefType() == RefType.REF) {
                    value = subState.resolveValue(outputDef.getRef());
                }
                //固定值
                else if (outputDef.getRefType() == RefType.FIXED) {
                    value = outputDef.getValue();
                }

                @SuppressWarnings("unchecked") List<Object> existList = (List<Object>) toResult.get(outputDef.getName());
                if (existList == null) {
                    existList = new ArrayList<>();
                }
                existList.add(value);
                toResult.put(outputDef.getName(), existList);
            }
        }
    }


    private String buildLoopStackId() {
        return this.getId() + "__loop__context";
    }


    public static class LoopContext implements Serializable {
        int currentIndex;
        Map<String, Object> subResult;
        // 本轮循环体终点分支数、尚未返回的终点分支数（支持一个循环体多个终点）
        int expectedReturns;
        int remainingReturns;

        public int getCurrentIndex() {
            return currentIndex;
        }

        public void setCurrentIndex(int currentIndex) {
            this.currentIndex = currentIndex;
        }

        public Map<String, Object> getSubResult() {
            return subResult;
        }

        public void setSubResult(Map<String, Object> subResult) {
            this.subResult = subResult;
        }

        public int getExpectedReturns() {
            return expectedReturns;
        }

        public void setExpectedReturns(int expectedReturns) {
            this.expectedReturns = expectedReturns;
        }

        public int getRemainingReturns() {
            return remainingReturns;
        }

        public void setRemainingReturns(int remainingReturns) {
            this.remainingReturns = remainingReturns;
        }

    }
}
