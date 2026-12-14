package cn.neosong.study.ai;

import cn.neosong.study.exception.ApiException;
import cn.neosong.study.infrastructure.Json;
import cn.neosong.study.service.CourseMaterialService;
import cn.neosong.study.tool.CalendarTool;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class LangChainModelClient implements ModelClient {
    public interface RoutingAi {
        @SystemMessage(fromResource = "prompts/route.txt")
        Route route(@MemoryId String session, @UserMessage String input);
    }

    public interface PlanningAi {
        @SystemMessage(fromResource = "prompts/generate.txt")
        PlanOutput generate(@UserMessage String input);

        @SystemMessage(fromResource = "prompts/modify.txt")
        PlanOutput modify(@UserMessage String input);

        @SystemMessage(fromResource = "prompts/replan.txt")
        ReplanOutput replan(@UserMessage String input);
    }

    public interface ConfirmationAi {
        @SystemMessage(fromResource = "prompts/confirm.txt")
        String confirm(@UserMessage String authorizedProposalId);
    }

    private final ChatModel model;
    private final Json json;
    private final CourseMaterialService materials;
    private final RoutingAi router;
    private final PlanningAi planner;

    public LangChainModelClient(ChatModel model, Json json, ObjectMapper mapper, CourseMaterialService materials,
                                @Value("${app.model.base-url}") String baseUrl) {
        this.model = model;
        this.json = json;
        this.materials = materials;
        boolean ark = ModelConfiguration.usesArk(baseUrl);
        ChatModel structured = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                if (ark) {
                    var jsonFormat = ChatRequestParameters.builder().responseFormat(ResponseFormat.JSON).build();
                    request = ChatRequest.builder().messages(request.messages())
                            .parameters(request.parameters().overrideWith(jsonFormat)).build();
                }
                ChatResponse response = model.chat(request);
                String text = response == null || response.aiMessage() == null ? null : response.aiMessage().text();
                if (text == null || text.isBlank()) throw ApiException.modelError("模型返回空响应，可重试");
                try {
                    if (!mapper.readTree(text).isObject()) throw ApiException.modelError("模型响应必须为 JSON 对象");
                    return response;
                } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                    throw ApiException.modelError("模型返回无效 JSON，可重试");
                }
            }
        };
        router = AiServices.builder(RoutingAi.class).chatModel(structured)
                .chatMemoryProvider(id -> MessageWindowChatMemory.builder().id(id).maxMessages(10).build()).build();
        planner = AiServices.create(PlanningAi.class, structured);
    }

    @Override
    public Route route(String sessionId, RouteInput input) {
        return invoke(() -> router.route(sessionId, json.write(input)));
    }

    @Override
    public PlanOutput generate(PlanningInput input) {
        return invoke(() -> planner.generate(planningJson(input)));
    }

    @Override
    public PlanOutput modify(PlanningInput input) {
        return invoke(() -> planner.modify(planningJson(input)));
    }

    @Override
    public ReplanOutput replan(ReplanInput input) {
        return invoke(() -> planner.replan(planningJson(input)));
    }

    @Override
    public void confirm(String proposalId, CalendarTool tool) {
        var confirmation = AiServices.builder(ConfirmationAi.class).chatModel(model).tools(tool)
                .maxSequentialToolsInvocations(1).build();
        invoke(() -> confirmation.confirm(proposalId));
    }

    private String planningJson(Record input) {
        return json.write(Map.of("request", input, "courseMaterials", materials.contents()));
    }

    private <T> T invoke(Supplier<T> action) {
        try {
            return action.get();
        } catch (ApiException e) {
            throw e;
        } catch (RuntimeException e) {
            for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                String type = cause.getClass().getSimpleName();
                if (type.contains("Timeout") || type.contains("RateLimit") || type.contains("Connect")
                        || type.contains("Authentication")) {
                    throw ApiException.modelUnavailable("模型暂时不可用，请检查配置或稍后重试");
                }
                if (cause.getCause() == cause) break;
            }
            throw ApiException.modelError("模型未返回可处理的结果，请重试");
        }
    }
}
