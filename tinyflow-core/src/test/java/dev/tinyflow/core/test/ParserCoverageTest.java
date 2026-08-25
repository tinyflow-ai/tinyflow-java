package dev.tinyflow.core.test;

import dev.tinyflow.core.chain.ChainDefinition;
import dev.tinyflow.core.chain.DataType;
import dev.tinyflow.core.chain.Node;
import dev.tinyflow.core.chain.Parameter;
import dev.tinyflow.core.chain.RefType;
import dev.tinyflow.core.node.BaseNode;
import dev.tinyflow.core.parser.ChainParser;
import org.junit.Test;

import static org.junit.Assert.*;

/** 验证前端公共字段、参数默认值和所有内置节点类型的解析注册。 */
public class ParserCoverageTest {

    @Test
    public void parsesAllBuiltInNodeTypesAndCommonFields() {
        String json = "{\"nodes\":["
                + node("s", "startNode", "Start") + ","
                + node("e", "endNode", "End") + ","
                + node("c", "codeNode", "Code") + ","
                + node("confirm", "confirmNode", "Confirm") + ","
                + node("http", "httpNode", "Http") + ","
                + node("knowledge", "knowledgeNode", "Knowledge") + ","
                + node("loop", "loopNode", "Loop") + ","
                + node("search", "searchEngineNode", "Search") + ","
                + node("template", "templateNode", "Template") + ","
                + node("llm", "llmNode", "Llm")
                + "],\"edges\":[]}";

        ChainDefinition definition = ChainParser.builder().build().parse(json);

        assertNotNull(definition);
        assertEquals(10, definition.getNodes().size());
        for (Node node : definition.getNodes()) {
            assertTrue(node instanceof BaseNode);
            assertNotNull("节点名称应从 data.title 解析", node.getName());
        }
    }

    @Test
    public void parsesFormDefaultsAndNestedChildren() {
        String json = "{\"nodes\":[{\"id\":\"s\",\"type\":\"startNode\",\"data\":{"
                + "\"parameters\":[{\"id\":\"p\",\"name\":\"profile\",\"refType\":\"form\","
                + "\"children\":[{\"name\":\"city\",\"dataType\":\"String\"}]}]}}],\"edges\":[]}";

        BaseNode start = (BaseNode) ChainParser.builder().build().parse(json).getNodeById("s");
        Parameter parameter = start.getParameters().get(0);

        assertEquals(RefType.FORM, parameter.getRefType());
        assertEquals(DataType.String, parameter.getDataType());
        assertEquals("text", parameter.getContentType());
        assertEquals("input", parameter.getFormType());
        assertEquals("profile", parameter.getFormLabel());
        assertEquals(1, parameter.getChildren().size());
    }

    @Test
    public void builderCustomParserOverridesDefaultParser() {
        final StartNodeMarkerParser custom = new StartNodeMarkerParser();
        ChainParser parser = ChainParser.builder().addParser("startNode", custom).build();
        parser.parse("{\"nodes\":[{\"id\":\"s\",\"type\":\"startNode\",\"data\":{}}],\"edges\":[]}");
        assertTrue(custom.called);
    }

    private static String node(String id, String type, String title) {
        return "{\"id\":\"" + id + "\",\"type\":\"" + type + "\",\"data\":{\"title\":\"" + title + "\"}}";
    }

    private static class StartNodeMarkerParser extends dev.tinyflow.core.parser.BaseNodeParser<dev.tinyflow.core.node.StartNode> {
        private boolean called;

        @Override
        protected dev.tinyflow.core.node.StartNode doParse(com.alibaba.fastjson.JSONObject root,
                                                            com.alibaba.fastjson.JSONObject data,
                                                            com.alibaba.fastjson.JSONObject chain) {
            called = true;
            return new dev.tinyflow.core.node.StartNode();
        }
    }
}
