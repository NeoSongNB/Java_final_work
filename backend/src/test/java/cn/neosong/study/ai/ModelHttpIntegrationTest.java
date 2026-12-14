package cn.neosong.study.ai;

import cn.neosong.study.StudyApplication;
import cn.neosong.study.domain.GoalConstraints;
import cn.neosong.study.service.ConfirmationService;
import cn.neosong.study.service.PlanService;
import cn.neosong.study.service.SessionService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.model.chat.ChatModel;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import static org.assertj.core.api.Assertions.assertThat;

class ModelHttpIntegrationTest {
    @TestConfiguration(proxyBeanMethods = false)
    static class Fixture {
        @Bean @Primary
        ChatModel loopbackModel(@Value("${wire.base-url}") String url) {
            return ModelConfiguration.openAiCompatible(url, "loopback-test-token", "test-model", Duration.ofSeconds(5), true);
        }

        @Bean @Primary
        Clock fixedClock() {
            return Clock.fixed(Instant.parse("2026-12-14T01:00:00Z"), ZoneId.of("Asia/Shanghai"));
        }
    }

    @Test
    void openAiCompatibleHttpRoundTripDispatchesActualToolAndCommits(@TempDir Path directory) throws Exception {
        var mapper = new ObjectMapper();
        var calls = new CopyOnWriteArrayList<JsonNode>();
        var proposalId = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", request -> {
            try (request) {
                if (!"Bearer loopback-test-token".equals(request.getRequestHeaders().getFirst("Authorization"))
                        || !"POST".equals(request.getRequestMethod())) {
                    request.sendResponseHeaders(401, -1);
                    return;
                }
                JsonNode body = mapper.readTree(request.getRequestBody());
                calls.add(body);
                Map<String, ?> message;
                String finish;
                switch (calls.size()) {
                    case 1 -> {
                        message = Map.of("role", "assistant", "content", """
                                {"tasks":[{"title":"线程复习","date":"2026-12-14","estimatedMinutes":30,
                                  "sourceRef":"JAVA-THREAD-01"}],"needsClarification":false}
                                """);
                        finish = "stop";
                    }
                    case 2 -> {
                        String arguments = mapper.writeValueAsString(Map.of("proposalId", proposalId.get()));
                        message = Map.of("role", "assistant", "tool_calls", List.of(Map.of(
                                "id", "fixture-call", "type", "function",
                                "function", Map.of("name", "writeSchedule", "arguments", arguments))));
                        finish = "tool_calls";
                    }
                    case 3 -> {
                        message = Map.of("role", "assistant", "content", "本地模拟返回");
                        finish = "stop";
                    }
                    default -> {
                        request.sendResponseHeaders(500, -1);
                        return;
                    }
                }
                byte[] response = mapper.writeValueAsBytes(Map.of("id", "fixture-" + calls.size(), "object",
                        "chat.completion", "created", 1797206400, "model", "test-model",
                        "choices", List.of(Map.of("index", 0, "message", message, "finish_reason", finish))));
                request.getResponseHeaders().set("Content-Type", "application/json");
                request.sendResponseHeaders(200, response.length);
                request.getResponseBody().write(response);
            }
        });
        server.start();
        try (var app = new SpringApplicationBuilder(StudyApplication.class, Fixture.class).web(WebApplicationType.NONE)
                .run("--spring.main.banner-mode=off", "--logging.level.root=WARN",
                        "--wire.base-url=http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                        "--app.model.base-url=" + ModelConfiguration.ARK_URL,
                        "--app.database=" + directory.resolve("study.db"),
                        "--app.schedule=" + directory.resolve("schedule.txt"),
                        "--app.operations=" + directory.resolve("operations.txt"))) {
            String session = app.getBean(SessionService.class).create();
            PlanService plans = app.getBean(PlanService.class);
            var draft = plans.generate(session, new GoalConstraints("Java 线程", LocalDate.parse("2026-12-14"),
                    LocalDate.parse("2026-12-20"), 45, 60, List.of()));
            proposalId.set(draft.id());
            assertThat(plans.list()).isEmpty();
            var confirmation = app.getBean(ConfirmationService.class).confirm(draft.id(), session, true, null);
            assertThat(confirmation.scheduleSynced()).isTrue();
            assertThat(confirmation.plan().tasks()).hasSize(1);
            assertThat(plans.list()).hasSize(1);
            assertThat(Files.readString(directory.resolve("schedule.txt"))).contains("JAVA-THREAD-01");
            assertThat(calls).hasSize(3);
            assertThat(calls.get(0).path("tools").isMissingNode()).isTrue();
            assertThat(calls.get(0).at("/response_format/type").asText()).isEqualTo("json_object");
            assertThat(calls.get(0).path("reasoning_effort").asText()).isEqualTo("none");
            assertThat(calls.get(0).path("messages").toString()).contains("JAVA-THREAD-01", "Java 线程");
            assertThat(calls.get(1).at("/tools/0/function/name").asText()).isEqualTo("writeSchedule");
            assertThat(calls.get(1).path("response_format").isMissingNode()).isTrue();
            assertThat(calls.get(1).path("reasoning_effort").asText()).isEqualTo("none");
            assertThat(calls.get(2).path("messages").toString()).contains("fixture-call", "SQLite transaction committed");
        } finally {
            server.stop(0);
        }
    }
}
