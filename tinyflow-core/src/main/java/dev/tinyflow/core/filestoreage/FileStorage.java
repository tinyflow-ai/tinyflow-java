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
package dev.tinyflow.core.filestoreage;

import dev.tinyflow.core.chain.Chain;
import dev.tinyflow.core.node.BaseNode;

import java.io.InputStream;
import java.util.Map;

/** 文件存储抽象，用于隔离本地、对象存储等文件后端。 */
public interface FileStorage {

    String saveFile(InputStream stream, Map<String, String> headers, BaseNode node, Chain chain);

}
