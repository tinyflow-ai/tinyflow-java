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

import java.util.List;

/**
 * 触发器持久化抽象；生产环境可替换为数据库或分布式队列实现。
 */
public interface TriggerStore {
    Trigger save(Trigger trigger);

    boolean remove(String triggerId);

    Trigger find(String triggerId);

    List<Trigger> findDue(long uptoTimestamp);

    List<Trigger> findAllPending();

    /**
     * Atomically claims a pending trigger for execution. Persistent stores should
     * implement this with a compare-and-set or lease. The default keeps source
     * compatibility for simple stores, but is only best-effort under concurrency.
     */
    default boolean claim(String triggerId) {
        return find(triggerId) != null;
    }

    /**
     * Releases a claim when submission to the worker fails.
     */
    default void release(String triggerId) {
    }
}
