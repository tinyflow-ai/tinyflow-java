package dev.tinyflow.core.test;

import dev.tinyflow.core.util.TextTemplate;
import org.junit.After;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

/** 覆盖模板静态文本、路径取值、兜底、集合和 JSON 转义等公共行为。 */
public class TextTemplateTest {

    @After
    public void clearTemplateCaches() {
        TextTemplate.clearCache();
    }

    @Test
    public void rendersNestedPathAndPrimitiveValues() {
        Map<String, Object> user = new HashMap<String, Object>();
        user.put("name", "Alice");
        user.put("age", 18);
        Map<String, Object> root = new HashMap<String, Object>();
        root.put("user", user);

        assertEquals("Alice is 18", TextTemplate.of("{{user.name}} is {{user.age}}").formatToString(root));
    }

    @Test
    public void supportsFallbackChainAndExplicitEmptyFallback() {
        Map<String, Object> root = new HashMap<String, Object>();
        root.put("nickname", "N");
        assertEquals("N", TextTemplate.of("{{missing ?? nickname ?? 'unknown'}}").formatToString(root));
        assertEquals("prefix  suffix", TextTemplate.of("prefix {{missing ?? }} suffix").formatToString(root));
    }

    @Test(expected = IllegalArgumentException.class)
    public void missingRequiredValueFailsWithHelpfulException() {
        TextTemplate.of("Hello {{missing}}").formatToString(new HashMap<String, Object>());
    }

    @Test
    public void formatsCollectionsAsJsonAndCanMergeMultipleRoots() {
        Map<String, Object> first = new HashMap<String, Object>();
        first.put("items", Arrays.asList("a", "b"));
        Map<String, Object> second = new HashMap<String, Object>();
        second.put("name", "tinyflow");

        assertEquals("tinyflow [\"a\",\"b\"]", TextTemplate.of("{{name}} {{items}}").formatToString(Arrays.asList(first, second)));
    }

    @Test
    public void escapesJsonStringOutput() {
        Map<String, Object> root = new HashMap<String, Object>();
        root.put("value", "a\"b\n");
        assertEquals("a\\\"b\\n", TextTemplate.of("{{value}}").formatToString(root, true));
    }

    @Test
    public void cachesEquivalentTemplates() {
        assertSame(TextTemplate.of("hello"), TextTemplate.of("hello"));
    }
}
