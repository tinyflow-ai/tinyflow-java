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
package dev.tinyflow.core.chain.event;


import dev.tinyflow.core.chain.Chain;

import java.util.Map;

/** 流程从持久化状态恢复执行事件。 */
public class ChainResumeEvent extends BaseEvent {

    private final Map<String, Object> variables;

    public ChainResumeEvent(Chain chain, Map<String, Object> variables) {
        super(chain);
        this.variables = variables;
    }

    public Map<String, Object> getVariables() {
        return variables;
    }

    @Override
    public String toString() {
        return "ChainResumeEvent{" +
            "variables=" + variables +
            ", chain=" + chain +
            '}';
    }
}
