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

/** 前端参数与运行时之间共享的数据类型枚举。 */
public enum DataType {
    Array("Array"),
    Object("Object"),
    String("String"),
    Number("Number"),
    Boolean("Boolean"),
    File("File"),

    Array_Object("Array<Object>"),
    Array_String("Array<String>"),
    Array_Number("Array<Number>"),
    Array_Boolean("Array<Boolean>"),
    Array_File("Array<File>"),
    ;

    private final String value;

    DataType(String value) {
        this.value = value;
    }

    public String getValue() {
        return value;
    }

    @Override
    public String toString() {
        return value;
    }

    public static DataType ofValue(String value) {
        for (DataType type : DataType.values()) {
            if (type.value.equalsIgnoreCase(value)) {
                return type;
            }
        }
        return null;
    }
}
