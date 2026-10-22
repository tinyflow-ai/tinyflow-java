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
package dev.tinyflow.core.chain.runtime;

import dev.tinyflow.core.chain.*;
import dev.tinyflow.core.chain.event.ChainStatusChangeEvent;
import dev.tinyflow.core.chain.listener.ChainErrorListener;
import dev.tinyflow.core.chain.listener.ChainEventListener;
import dev.tinyflow.core.chain.listener.ChainOutputListener;
import dev.tinyflow.core.chain.listener.NodeErrorListener;
import dev.tinyflow.core.chain.repository.ChainDefinitionRepository;
import dev.tinyflow.core.chain.repository.ChainStateField;
import dev.tinyflow.core.chain.repository.ChainStateRepository;
import dev.tinyflow.core.chain.repository.NodeStateRepository;
import dev.tinyflow.core.util.StringUtil;

import java.util.*;
import java.util.concurrent.*;

/**
 * TinyFlow 最新 ChainExecutor
 * <p>
 * 说明:
 * * 负责触发 Chain 执行 / 恢复
 * * 不持有长时间运行的 Chain 实例
 * * 支持 async-only 架构
 */
public class ChainExecutor {


    private final ChainDefinitionRepository definitionRepository;
    private final ChainStateRepository chainStateRepository;
    private final NodeStateRepository nodeStateRepository;
    private final TriggerScheduler triggerScheduler;
    private final EventManager eventManager = new EventManager();

    private long stateUpdateTimeoutMs = Chain.DEFAULT_STATE_UPDATE_TIMEOUT_MS;
    private long stateUpdateMaxRetryDelayMs = Chain.DEFAULT_STATE_UPDATE_MAX_RETRY_DELAY_MS;

    public ChainExecutor(ChainDefinitionRepository definitionRepository
            , ChainStateRepository chainStateRepository
            , NodeStateRepository nodeStateRepository
    ) {
        this.definitionRepository = definitionRepository;
        this.chainStateRepository = chainStateRepository;
        this.nodeStateRepository = nodeStateRepository;
        this.triggerScheduler = ChainRuntime.triggerScheduler();
        this.triggerScheduler.registerConsumer(this::accept);
    }


    public ChainExecutor(ChainDefinitionRepository definitionRepository
            , ChainStateRepository chainStateRepository
            , NodeStateRepository nodeStateRepository
            , TriggerScheduler triggerScheduler) {
        this.definitionRepository = definitionRepository;
        this.chainStateRepository = chainStateRepository;
        this.nodeStateRepository = nodeStateRepository;
        this.triggerScheduler = triggerScheduler;
        this.triggerScheduler.registerConsumer(this::accept);
    }


    /**
     * 执行指定的流程定义
     *
     * @param definitionId 流程定义ID，用于标识哪个流程定义
     * @param variables    执行上下文变量集合，包含节点执行所需的参数和数据
     * @return 执行结果映射表，包含节点执行后的输出数据
     */
    public Map<String, Object> execute(String definitionId, Map<String, Object> variables) {
        return execute(definitionId, variables, Collections.emptyMap(), Long.MAX_VALUE, TimeUnit.SECONDS);
    }


    /**
     * 执行指定的流程定义
     *
     * @param definitionId 流程定义ID，用于标识哪个流程定义
     * @param variables    执行上下文变量集合，包含节点执行所需的参数和数据
     * @param environment  执行环境变量集合，包含节点执行所需的参数和数据
     * @return 执行结果映射表，包含节点执行后的输出数据
     */
    public Map<String, Object> execute(String definitionId, Map<String, Object> variables, Map<String, Object> environment) {
        return execute(definitionId, variables, environment, Long.MAX_VALUE, TimeUnit.SECONDS);
    }


    /**
     * 执行指定的流程定义
     *
     * @param definitionId 流程定义ID，用于标识哪个流程定义
     * @param variables    执行上下文变量集合，包含节点执行所需的参数和数据
     * @param environment  执行环境变量集合，包含节点执行所需的参数和数据
     * @param timeout      执行超时时间
     * @param unit         执行超时时间单位
     * @return 执行结果映射表，包含节点执行后的输出数据
     */
    public Map<String, Object> execute(String definitionId, Map<String, Object> variables, Map<String, Object> environment, long timeout, TimeUnit unit) {
        Chain chain = createChain(definitionId, null);
        return this.startOrResume(chain, variables, environment, false, timeout, unit);
    }

    /**
     * 清理默认状态
     *
     * @param result 执行结果
     */
    public void clearDefaultStates(Map<String, Object> result) {
        if (result == null || result.isEmpty()) {
            return;
        }
        try {
            result.remove(ChainConsts.SCHEDULE_NEXT_NODE_DISABLED_KEY);
            result.remove(ChainConsts.NODE_STATE_STATUS_KEY);
            result.remove(ChainConsts.CHAIN_STATE_STATUS_KEY);
            result.remove(ChainConsts.CHAIN_STATE_MESSAGE_KEY);
        } catch (UnsupportedOperationException ignored) {
            // Some final nodes may return immutable results.
        }
    }

    public String executeAsync(String definitionId, Map<String, Object> variables) {
        return executeAsync(definitionId, variables, Collections.emptyMap());
    }

    public String executeAsync(String definitionId, Map<String, Object> variables, Map<String, Object> environment) {
        Chain chain = createChain(definitionId, null);
        chain.start(variables, environment);
        return chain.getStateInstanceId();
    }


    /**
     * 执行指定节点的业务逻辑
     *
     * @param definitionId 流程定义ID，用于标识哪个流程定义
     * @param nodeId       节点ID，用于标识要执行的具体节点
     * @param variables    执行上下文变量集合，包含节点执行所需的参数和数据
     * @return 执行结果映射表，包含节点执行后的输出数据
     */
    public Map<String, Object> executeNode(String definitionId, String nodeId, Map<String, Object> variables) {
        ChainDefinition chainDefinitionById = definitionRepository.getChainDefinitionById(definitionId);
        Node node = chainDefinitionById.getNodeById(nodeId);
        Chain temp = createChain(definitionId, null);
        if (variables != null && !variables.isEmpty()) {
            temp.updateStateSafely(s -> {
                s.getMemory().putAll(variables);
                return EnumSet.of(ChainStateField.MEMORY);
            });
        }
        return node.execute(temp);
    }


    /**
     * 获取指定节点的参数列表
     *
     * @param definitionId 链定义ID，用于定位具体的链定义
     * @param nodeId       节点ID，用于在链定义中定位具体节点
     * @return 返回指定节点的参数列表
     */
    public List<Parameter> getNodeParameters(String definitionId, String nodeId) {
        ChainDefinition chainDefinitionById = definitionRepository.getChainDefinitionById(definitionId);
        Node node = chainDefinitionById.getNodeById(nodeId);
        return node.getParameters();
    }


    /**
     * 恢复执行指定状态实例的流程
     *
     * @param stateInstanceId 状态实例ID，用于标识要恢复的流程状态
     * @param variables       执行上下文变量集合，包含节点执行所需的参数和数据
     * @return 执行结果映射表，包含节点执行后的输出数据
     */
    public Map<String, Object> resume(String stateInstanceId, Map<String, Object> variables) {
        return resume(stateInstanceId, variables, Collections.emptyMap(), Long.MAX_VALUE, TimeUnit.SECONDS);
    }


    /**
     * 恢复执行指定状态实例的流程
     *
     * @param stateInstanceId 状态实例ID，用于标识要恢复的流程状态
     * @param variables       执行上下文变量集合，包含节点执行所需的参数和数据
     * @param environment     环境变量集合，包含节点执行所需的环境参数和数据
     * @return 执行结果映射表，包含节点执行后的输出数据
     */
    public Map<String, Object> resume(String stateInstanceId, Map<String, Object> variables, Map<String, Object> environment) {
        return resume(stateInstanceId, variables, environment, Long.MAX_VALUE, TimeUnit.SECONDS);
    }


    /**
     * 恢复执行指定状态实例的流程
     *
     * @param stateInstanceId 状态实例ID，用于标识要恢复的流程状态
     * @param variables       执行上下文变量集合，包含节点执行所需的参数和数据
     * @param environment     环境变量集合，包含节点执行所需 环境参数和数据
     * @param timeout         超时时间
     * @param unit            超时时间单位
     * @return 执行结果映射表，包含节点执行后的输出数据
     */
    public Map<String, Object> resume(String stateInstanceId, Map<String, Object> variables, Map<String, Object> environment, long timeout, TimeUnit unit) {
        ChainState state = chainStateRepository.load(stateInstanceId);
        if (state == null) {
            throw new ChainStateNotFoundException(stateInstanceId);
        }
        Chain chain = createChain(state.getChainDefinitionId(), stateInstanceId);
        return this.startOrResume(chain, variables, environment, true, timeout, unit);
    }

    /**
     * 启动或恢复执行流程
     *
     * @param chain       链实例
     * @param variables   执行上下文变量集合
     * @param environment 环境变量集合
     * @param isResume    是否为恢复执行
     * @param timeout     超时时间
     * @param unit        超时时间单位
     * @return 执行结果映射表
     */
    private Map<String, Object> startOrResume(Chain chain, Map<String, Object> variables, Map<String, Object> environment, boolean isResume, long timeout, TimeUnit unit) {
        String stateInstanceId = chain.getStateInstanceId();
        CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
        ChainEventListener listener = (event, c) -> {
            if (event instanceof ChainStatusChangeEvent && c.getStateInstanceId().equals(stateInstanceId)) {
                ChainStatusChangeEvent evt = (ChainStatusChangeEvent) event;
                ChainStatus status = evt.getStatus();
                if (status.isTerminal()) {
                    ChainState stateResult = chainStateRepository.load(stateInstanceId);
                    if (status.isSuccess()) {
                        Map<String, Object> execResult = stateResult.getExecuteResult();
                        future.complete(execResult != null
                                ? execResult : Collections.emptyMap());
                    } else {
                        String message = stateResult.getError() == null
                                ? "Chain execution failed with status " + status
                                : stateResult.getError().getMessage();
                        future.completeExceptionally(new ChainException(message));
                    }
                }
                // 挂起状态
                else if (status == ChainStatus.SUSPEND) {
                    future.completeExceptionally(new ChainSuspendException(
                            "Chain is suspended"
                            , c.getStateInstanceId()
                            , ((ChainStatusChangeEvent) event).getChain().getState().getSuspendForParameters())
                    );
                }
            }
        };

        ChainErrorListener errorListener = (error, c) -> {
            if (c.getStateInstanceId().equals(stateInstanceId)) {
                future.completeExceptionally(error);
            }
        };

        try {
            this.addEventListener(listener);
            this.addErrorListener(errorListener);
            if (isResume) {
                chain.resume(variables, environment);
            } else {
                chain.start(variables, environment);
            }
            Map<String, Object> result = future.get(timeout, unit);
            clearDefaultStates(result);
            return result;
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new RuntimeException("Execution timed out", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            throw new RuntimeException("Execution interrupted", e);
        } catch (Throwable e) {
            future.cancel(true);
            Throwable err = e;
            if (e instanceof ExecutionException) {
                err = e.getCause();
            }
            if (err instanceof RuntimeException) {
                throw (RuntimeException) err;
            } else {
                throw new RuntimeException("Execution failed", err.getCause());
            }
        } finally {
            this.removeEventListener(listener);
            this.removeErrorListener(errorListener);
        }
    }


    public void resumeAsync(String stateInstanceId) {
        this.resumeAsync(stateInstanceId, Collections.emptyMap());
    }


    public void resumeAsync(String stateInstanceId, Map<String, Object> variables) {
        this.resumeAsync(stateInstanceId, variables, Collections.emptyMap());
    }

    public void resumeAsync(String stateInstanceId, Map<String, Object> variables, Map<String, Object> environment) {
        ChainState state = chainStateRepository.load(stateInstanceId);
        if (state == null) {
            return;
        }

        ChainDefinition definition = definitionRepository.getChainDefinitionById(state.getChainDefinitionId());
        if (definition == null) {
            return;
        }

        Chain chain = createChain(state.getChainDefinitionId(), state.getInstanceId());
        chain.resume(variables, environment);
    }


    private Chain createChain(String definitionId, String stateInstanceId) {
        ChainDefinition definition = definitionRepository.getChainDefinitionById(definitionId);
        if (definition == null) {
            throw new ChainDefinitionNotFoundException(definitionId);
        }

        stateInstanceId = StringUtil.hasText(stateInstanceId) ? stateInstanceId : UUID.randomUUID().toString();
        Chain chain = new Chain(definition, stateInstanceId);
        chain.setTriggerScheduler(triggerScheduler);
        chain.setChainStateRepository(chainStateRepository);
        chain.setNodeStateRepository(nodeStateRepository);
        chain.setEventManager(eventManager);
        chain.setStateUpdateTimeoutMs(stateUpdateTimeoutMs);
        chain.setStateUpdateMaxRetryDelayMs(stateUpdateMaxRetryDelayMs);

        return chain;
    }


    private void accept(Trigger trigger, ExecutorService worker) {
        ChainState state = chainStateRepository.load(trigger.getStateInstanceId());
        if (state == null) {
            throw new ChainException("Chain state not found");
        }


        ChainDefinition definition = definitionRepository.getChainDefinitionById(state.getChainDefinitionId());
        if (definition == null) {
            throw new ChainException("Chain definition not found");
        }

        Chain chain = new Chain(definition, trigger.getStateInstanceId());
        chain.setTriggerScheduler(triggerScheduler);
        chain.setChainStateRepository(chainStateRepository);
        chain.setNodeStateRepository(nodeStateRepository);
        chain.setEventManager(eventManager);
        chain.setStateUpdateTimeoutMs(stateUpdateTimeoutMs);
        chain.setStateUpdateMaxRetryDelayMs(stateUpdateMaxRetryDelayMs);

        String nodeId = trigger.getNodeId();
        if (nodeId == null) {
            throw new ChainException("Node ID not found in trigger.");
        }

        Node node = definition.getNodeById(nodeId);
        if (node == null) {
            throw new ChainException("Node not found in definition(id: " + definition.getId() + ")");
        }

        chain.executeNode(node, trigger);
    }


    public synchronized void addEventListener(Class<? extends Event> eventClass, ChainEventListener listener) {
        eventManager.addEventListener(eventClass, listener);
    }

    public synchronized void addEventListener(ChainEventListener listener) {
        eventManager.addEventListener(listener);
    }

    public synchronized void removeEventListener(ChainEventListener listener) {
        eventManager.removeEventListener(listener);
    }

    public synchronized void removeEventListener(Class<? extends Event> eventClass, ChainEventListener listener) {
        eventManager.removeEventListener(eventClass, listener);
    }

    public synchronized void addErrorListener(ChainErrorListener listener) {
        eventManager.addChainErrorListener(listener);
    }

    public synchronized void removeErrorListener(ChainErrorListener listener) {
        eventManager.removeChainErrorListener(listener);
    }

    public synchronized void addNodeErrorListener(NodeErrorListener listener) {
        eventManager.addNodeErrorListener(listener);
    }

    public synchronized void removeNodeErrorListener(NodeErrorListener listener) {
        eventManager.removeNodeErrorListener(listener);
    }

    public void addOutputListener(ChainOutputListener outputListener) {
        eventManager.addOutputListener(outputListener);
    }

    public ChainDefinitionRepository getDefinitionRepository() {
        return definitionRepository;
    }

    public ChainStateRepository getChainStateRepository() {
        return chainStateRepository;
    }

    public NodeStateRepository getNodeStateRepository() {
        return nodeStateRepository;
    }

    public TriggerScheduler getTriggerScheduler() {
        return triggerScheduler;
    }

    public EventManager getEventManager() {
        return eventManager;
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
}
