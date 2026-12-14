package cn.neosong.study.ai;

import cn.neosong.study.StudyApplication;
import cn.neosong.study.exception.ApiException;
import cn.neosong.study.infrastructure.Json;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

public final class BrowserAcceptanceHost {
    public static void main(String[] args) {
        new SpringApplicationBuilder(StudyApplication.class, Fixture.class).run(args);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixture {
        @Bean @Primary
        Clock testClock(@Value("${browser.clock-file}") Path dateFile) {
            return new Clock() {
                @Override public ZoneId getZone() { return ZoneId.of("Asia/Shanghai"); }
                @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
                @Override public Instant instant() {
                    try {
                        return LocalDate.parse(Files.readString(dateFile).strip()).atStartOfDay(getZone()).toInstant();
                    } catch (IOException e) {
                        throw new IllegalStateException("Cannot read browser acceptance date file", e);
                    }
                }
            };
        }

        @Bean @Primary
        ChatModel acceptanceModel(@Qualifier("studyChatModel") ChatModel upstream,
                                  @Value("${browser.mode:offline}") String mode,
                                  @Value("${browser.limit:0}") int limit,
                                  @Value("${app.model.base-url}") String baseUrl,
                                  @Value("${app.model.name}") String name, Json json, ObjectMapper mapper) {
            if ("live".equals(mode)) {
                if (!ModelConfiguration.usesArk(baseUrl) || !"doubao-seed-2-1-lite-260915".equals(name)) {
                    throw new IllegalStateException("Unexpected live acceptance route");
                }
                return new Meter(upstream, limit);
            }
            if ("off".equals(mode)) return new Meter(upstream, 0);
            if ("offline".equals(mode)) return new Scripted(json, mapper);
            throw new IllegalStateException("Unknown acceptance mode");
        }
    }

    private static final class Meter implements ChatModel {
        private final ChatModel upstream;
        private final int limit;
        private int sent;
        private boolean failed;

        private Meter(ChatModel upstream, int limit) {
            if (limit < 0 || limit > 9) throw new IllegalArgumentException("Invalid browser limit");
            this.upstream = upstream;
            this.limit = limit;
        }

        @Override
        public synchronized ChatResponse doChat(ChatRequest request) {
            int inputBytes = request.messages().toString().getBytes(StandardCharsets.UTF_8).length;
            if (failed || sent >= limit || inputBytes > 16000) {
                throw ApiException.modelUnavailable("浏览器验收已停止模型请求");
            }
            int call = ++sent;
            System.out.printf("BROWSER_ARK sent=%d inputBytes=%d%n", call, inputBytes);
            try {
                var bounded = ChatRequest.builder().messages(request.messages()).parameters(request.parameters()
                        .overrideWith(ChatRequestParameters.builder().maxOutputTokens(1200).build())).build();
                var response = upstream.chat(bounded);
                var usage = response.tokenUsage();
                long toolCalls = response.aiMessage().hasToolExecutionRequests()
                        ? response.aiMessage().toolExecutionRequests().stream()
                                .filter(tool -> "writeSchedule".equals(tool.name())).count() : 0;
                System.out.printf("BROWSER_ARK response=%d model=%s input=%s output=%s calendarCalls=%d%n",
                        call, response.modelName(), usage == null ? 0 : usage.inputTokenCount(),
                        usage == null ? 0 : usage.outputTokenCount(), toolCalls);
                return response;
            } catch (RuntimeException failure) {
                failed = true;
                System.out.printf("BROWSER_ARK failure=%d type=%s%n", call, failure.getClass().getSimpleName());
                throw failure;
            }
        }
    }

    private record Scripted(Json json, ObjectMapper mapper) implements ChatModel {
        @Override
        public ChatResponse doChat(ChatRequest request) {
            String prompt = request.messages().stream().filter(SystemMessage.class::isInstance)
                    .map(SystemMessage.class::cast).findFirst().orElseThrow().text();
            if (request.messages().stream().anyMatch(ToolExecutionResultMessage.class::isInstance)) {
                return ChatResponse.builder().aiMessage(AiMessage.from("工具处理完成")).build();
            }
            String input = request.messages().stream().filter(UserMessage.class::isInstance).map(UserMessage.class::cast)
                    .reduce((first, last) -> last).orElseThrow().singleText();
            if (prompt.contains("必须先调用一次")) {
                return ChatResponse.builder().aiMessage(AiMessage.from(ToolExecutionRequest.builder().id("offline-calendar")
                        .name("writeSchedule").arguments(json.write(Map.of("proposalId", input.strip()))).build())).build();
            }
            JsonNode args;
            try (var parser = mapper.createParser(input)) {
                // The service appends its output schema after the input object.
                args = mapper.reader().without(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .readTree(parser);
            } catch (IOException e) {
                throw new IllegalStateException("Cannot read scripted acceptance input", e);
            }
            Object body;
            if (prompt.contains("负责识别")) {
                body = route(args);
            } else if (prompt.contains("移动现有未完成任务")) {
                JsonNode planning = args.path("request");
                var dates = new ArrayList<Map<String, String>>();
                for (JsonNode task : planning.path("unfinishedTasks")) {
                    int index = dates.size() % planning.path("availableDays").size();
                    dates.add(Map.of("taskId", task.path("taskId").asText(),
                            "date", planning.at("/availableDays/" + index + "/date").asText()));
                }
                body = Map.of("placements", dates, "needsClarification", false);
            } else if (prompt.contains("负责根据自然语言修改")) {
                body = modify(args.path("request"));
            } else {
                String first = args.at("/request/constraints/startDate").asText();
                body = Map.of("tasks", List.of(
                        proposed(null, "复习集合", first, "JAVA-COL-01"),
                        proposed(null, "复习线程", LocalDate.parse(first).plusDays(1).toString(), "JAVA-THREAD-01"),
                        proposed(null, "练习 JDBC 事务", LocalDate.parse(first).plusDays(2).toString(), "JAVA-JDBC-01")),
                        "needsClarification", false);
            }
            return ChatResponse.builder().aiMessage(AiMessage.from(json.write(body))).build();
        }

        private Object route(JsonNode request) {
            String message = request.path("message").asText();
            if (message.contains("网络样例")) throw ApiException.modelUnavailable("模型暂时不可用，请检查配置或稍后重试");
            if (message.contains("查看当前计划")) return Map.of("intent", "QUERY", "query", message.contains("进度") ? "PROGRESS" : "PLAN");
            if (message.contains("你好")) return Map.of("intent", "OTHER");
            if (message.contains("12月25日")) return Map.of("intent", "GENERATE", "constraints",
                    Map.of("examDate", "2026-12-25", "startDate", "2026-12-14", "weekendMinutes", 60));
            return Map.of("intent", "COLLECT", "constraints", Map.of("goal", "Java 考试复习", "weekdayMinutes", 45));
        }

        private Object modify(JsonNode planning) {
            var rows = new ArrayList<Map<String, Object>>();
            var instruction = planning.path("instruction").asText();
            var date = java.util.regex.Pattern.compile("2026-12-\\d{2}").matcher(instruction);
            String target = date.find() ? date.group() : "2026-12-17";
            for (JsonNode old : planning.path("currentTasks")) {
                String title = old.path("title").asText();
                boolean selected = instruction.contains("《" + title + "》") || !instruction.contains("《") && title.contains("线程");
                rows.add(proposed(old.path("id").asText(), title, selected
                        ? target : old.path("date").asText(), old.path("sourceRef").asText()));
            }
            return Map.of("tasks", rows, "needsClarification", false);
        }

        private Map<String, Object> proposed(String id, String title, String date, String ref) {
            Map<String, Object> row = new LinkedHashMap<>();
            if (id != null) row.put("id", id);
            row.put("title", title);
            row.put("date", date);
            row.put("sourceRef", ref);
            row.put("estimatedMinutes", 20);
            return row;
        }
    }
}
