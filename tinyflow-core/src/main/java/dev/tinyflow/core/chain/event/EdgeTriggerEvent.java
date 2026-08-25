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
import dev.tinyflow.core.chain.runtime.Trigger;

/** 边触发后调度目标节点事件。 */
public class EdgeTriggerEvent extends BaseEvent {

    private final Trigger trigger;

    public EdgeTriggerEvent(Chain chain, Trigger trigger) {
        super(chain);
        this.trigger = trigger;
    }

    public Trigger getTrigger() {
        return trigger;
    }
}
