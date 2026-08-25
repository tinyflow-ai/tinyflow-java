package dev.tinyflow.core.test;

import dev.tinyflow.core.chain.*;
import dev.tinyflow.core.node.EndNode;
import dev.tinyflow.core.node.StartNode;
import dev.tinyflow.core.util.CollectionUtil;
import dev.tinyflow.core.util.MapUtil;
import dev.tinyflow.core.util.StringUtil;
import org.junit.Test;

import java.util.*;

import static org.junit.Assert.*;

/** 覆盖枚举转换、参数复制、路径访问和流程拓扑模型行为。 */
public class ModelAndUtilityTest {

    @Test
    public void enumConversionsAreCaseInsensitiveWhereContractRequiresIt() {
        assertEquals(DataType.Array_Object, DataType.ofValue("array<object>"));
        assertEquals(RefType.FORM, RefType.ofValue("form"));
        assertNull(DataType.ofValue("unknown"));
        assertEquals(ChainStatus.SUCCEEDED, ChainStatus.fromValue(20));
        assertTrue(ChainStatus.SUCCEEDED.isTerminal());
        assertFalse(ChainStatus.RUNNING.isTerminal());
        assertEquals(NodeStatus.FAILED, NodeStatus.fromValue(21));
    }

    @Test
    public void parameterCloneKeepsValuesButIsIndependent() {
        Parameter source = new Parameter("name", DataType.String, true);
        source.setId("id");
        source.setEnums(Arrays.<Object>asList("a", "b"));
        Parameter child = new Parameter("child");
        source.addChild(child);

        Parameter copy = source.clone();

        assertNotSame(source, copy);
        assertEquals(source.getName(), copy.getName());
        assertEquals(source.getEnums(), copy.getEnums());
        assertNotSame(source.getChildren(), copy.getChildren());
    }

    @Test
    public void mapPathSupportsNestedMapsAndCollections() {
        Map<String, Object> item = new HashMap<String, Object>();
        item.put("name", "one");
        Map<String, Object> root = new HashMap<String, Object>();
        root.put("items", Collections.<Object>singletonList(item));

        assertEquals("one", MapUtil.getByPath(root, "items.name").toString().replace("[", "").replace("]", ""));
        assertNull(MapUtil.getByPath(root, "missing.path"));
    }

    @Test
    public void stringAndCollectionUtilitiesHandleNullAndWhitespace() {
        assertTrue(StringUtil.noText(" \t"));
        assertTrue(StringUtil.hasText("a", " b "));
        assertEquals("first", StringUtil.getFirstWithText("", "first", "second"));
        assertTrue(StringUtil.isNumeric(" 123 "));
        assertFalse(StringUtil.isNumeric("12a"));
        assertEquals("a", CollectionUtil.firstItem(Collections.singletonList("a")));
        assertNull(CollectionUtil.lastItem(Collections.<String>emptyList()));
    }

    @Test
    public void chainDefinitionBuildsTopologyAndGeneratesMissingNodeId() {
        ChainDefinition definition = new ChainDefinition();
        StartNode start = new StartNode();
        EndNode end = new EndNode();
        definition.addNode(start);
        end.setId("end");
        definition.addNode(end);
        Edge edge = new Edge();
        edge.setId("edge");
        edge.setSource(start.getId());
        edge.setTarget("end");
        definition.addEdge(edge);

        assertNotNull(start.getId());
        assertEquals(start, definition.getStartNodes().get(0));
        assertEquals(end, definition.getNodeById("end"));
        assertEquals(1, definition.getOutwardEdge(start.getId()).size());
        assertEquals(1, definition.getInwardEdge("end").size());
    }
}
