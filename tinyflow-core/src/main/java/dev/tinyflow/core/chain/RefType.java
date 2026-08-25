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

import com.alibaba.fastjson.annotation.JSONType;

@JSONType(typeName = "RefType")
/** 参数值来源类型，决定运行时从哪里解析参数。 */
public enum RefType {
    REF("ref"),
    FIXED("fixed"),
    INPUT("input"), // 开始节点
    FORM("form"), // 表单节点 和 确认节点等
    ;

    private final String value;

    RefType(String value) {
        this.value = value;
    }

    public String getValue() {
        return value;
    }

    @Override
    public String toString() {
        return value;
    }

    public static RefType ofValue(String value) {
        for (RefType type : RefType.values()) {
            if (type.value.equals(value)) {
                return type;
            }
        }
        return null;
    }
}
