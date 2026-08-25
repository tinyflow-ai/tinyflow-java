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
package dev.tinyflow.core.code;

import dev.tinyflow.core.chain.Chain;
import dev.tinyflow.core.node.CodeNode;
import groovy.lang.Binding;
import groovy.lang.GroovyShell;

import java.util.HashMap;
import java.util.Map;

/** Groovy 脚本运行时适配器，通过统一 CodeRuntimeEngine 接入 codeNode。 */
public class GroovyRuntimeEngine implements CodeRuntimeEngine {
    @Override
    public Map<String, Object> execute(String code, CodeNode node, Chain chain) {
        Binding binding = new Binding();

        Map<String, Object> parameterValues = chain.getState().resolveParameters(node);
        if (parameterValues != null) {
            parameterValues.forEach(binding::setVariable);
        }

        Map<String, Object> result = new HashMap<>();
        binding.setVariable("_result", result);
        binding.setVariable("_chain", chain);
        binding.setVariable("_state", chain.getNodeState(node.getId()));

        GroovyShell shell = new GroovyShell(binding);
        shell.evaluate(code);
        return result;
    }
}
