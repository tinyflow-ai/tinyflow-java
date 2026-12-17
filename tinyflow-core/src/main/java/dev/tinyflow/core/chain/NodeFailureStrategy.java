/**
 * Copyright (c) 2025-2026, Michael Yang 杨福海 (fuhai999@gmail.com).
 * <p>
 * Licensed under the GNU Lesser General Public License (LGPL) ,Version 3.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.gnu.org/licenses/lgpl-3.0.txt
 */
package dev.tinyflow.core.chain;

public enum NodeFailureStrategy {
    FAIL_FAST,
    SKIP_AND_CONTINUE;

    public static NodeFailureStrategy of(String value) {
        if (value == null || value.trim().isEmpty()) {
            return FAIL_FAST;
        }
        try {
            return valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException ignored) {
            return FAIL_FAST;
        }
    }
}
