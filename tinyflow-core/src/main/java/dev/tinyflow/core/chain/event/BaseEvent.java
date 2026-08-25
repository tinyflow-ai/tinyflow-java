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


import dev.tinyflow.core.chain.Event;
import dev.tinyflow.core.chain.Chain;

/** 所有链路事件的公共载体，保存事件发生时的 Chain 引用和时间信息。 */
public class BaseEvent implements Event {

    protected final Chain chain;

    public BaseEvent(Chain chain) {
        this.chain = chain;
    }

    public Chain getChain() {
        return chain;
    }
}
