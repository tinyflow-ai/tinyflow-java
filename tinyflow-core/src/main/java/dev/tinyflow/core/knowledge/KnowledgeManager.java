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
package dev.tinyflow.core.knowledge;


import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** 知识库 provider 的注册与查找中心。 */
public class KnowledgeManager {

    public List<KnowledgeProvider> providers = new CopyOnWriteArrayList<>();

    private static class ManagerHolder {
        private static final KnowledgeManager INSTANCE = new KnowledgeManager();
    }

    private KnowledgeManager() {
    }

    public static KnowledgeManager getInstance() {
        return ManagerHolder.INSTANCE;
    }

    public void registerProvider(KnowledgeProvider provider) {
        providers.add(provider);
    }

    public void removeProvider(KnowledgeProvider provider) {
        providers.remove(provider);
    }

    public Knowledge getKnowledge(Object knowledgeId) {
        for (KnowledgeProvider provider : providers) {
            Knowledge knowledge = provider.getKnowledge(knowledgeId);
            if (knowledge != null) {
                return knowledge;
            }
        }
        return null;
    }
}
