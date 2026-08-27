package dev.tinyflow.langchain4j.provider;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.tinyflow.core.llm.Llm;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

public class Langchain4jLlmTest {

    @Test
    public void mapsTinyflowOptionsIntoChatRequest() {
        AtomicReference<ChatRequest> captured = new AtomicReference<>();
        ChatModel model = (ChatModel) Proxy.newProxyInstance(
                ChatModel.class.getClassLoader(),
                new Class<?>[]{ChatModel.class},
                (proxy, method, args) -> {
                    if ("chat".equals(method.getName()) && args != null
                            && args.length == 1 && args[0] instanceof ChatRequest) {
                        captured.set((ChatRequest) args[0]);
                        return ChatResponse.builder().aiMessage(AiMessage.from("answer")).build();
                    }
                    if (method.getReturnType() == boolean.class) return false;
                    if (method.getReturnType() == int.class) return 0;
                    if (method.getReturnType() == long.class) return 0L;
                    return null;
                });

        Llm.MessageInfo message = new Llm.MessageInfo();
        message.setSystemMessage("system");
        message.setMessage("question");
        Llm.ChatOptions options = new Llm.ChatOptions();
        options.setTemperature(0.25f);
        options.setTopP(0.8f);
        options.setTopK(20);
        options.setMaxTokens(128);
        options.setStop(Arrays.asList("END"));

        Langchain4jLlm adapter = new Langchain4jLlm();
        adapter.setChatModel(model);
        assertEquals("answer", adapter.chat(message, options, null, null));

        ChatRequest request = captured.get();
        assertNotNull(request);
        assertEquals(0.25d, request.temperature(), 0.0001d);
        assertEquals(0.8d, request.topP(), 0.0001d);
        assertEquals(Integer.valueOf(20), request.topK());
        assertEquals(Integer.valueOf(128), request.maxOutputTokens());
        assertEquals(Arrays.asList("END"), request.stopSequences());
        assertEquals(2, request.messages().size());
    }
}
