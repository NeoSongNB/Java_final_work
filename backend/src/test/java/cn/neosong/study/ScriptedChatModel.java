package cn.neosong.study;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

final class ScriptedChatModel implements ChatModel {
    private final Queue<Function<ChatRequest, AiMessage>> steps = new ArrayDeque<>();

    void reply(String json) {
        steps.add(request -> AiMessage.from(json));
    }

    void fail(RuntimeException failure) {
        steps.add(request -> { throw failure; });
    }

    void checkAndReply(String json, String... evidence) {
        steps.add(request -> {
            assertThat(request.messages().toString()).contains(evidence);
            return AiMessage.from(json);
        });
    }

    void tool(String id) {
        steps.add(request -> {
            assertThat(request.parameters().toolSpecifications())
                    .extracting(spec -> spec.name()).containsExactly("writeSchedule");
            return AiMessage.from(ToolExecutionRequest.builder().id("call-1").name("writeSchedule")
                    .arguments("{\"proposalId\":\"" + id + "\"}").build());
        });
        steps.add(request -> {
            assertThat(request.messages().toString()).contains("call-1");
            return AiMessage.from("工具处理结束");
        });
    }

    void verifyUsed() {
        assertThat(steps).isEmpty();
    }

    @Override
    public synchronized ChatResponse doChat(ChatRequest request) {
        var step = steps.poll();
        if (step == null) throw new AssertionError("Unexpected model request");
        return ChatResponse.builder().aiMessage(step.apply(request)).build();
    }
}
