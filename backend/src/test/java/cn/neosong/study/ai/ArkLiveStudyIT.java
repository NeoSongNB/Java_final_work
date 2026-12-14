package cn.neosong.study.ai;

import cn.neosong.study.StudyApplication;
import cn.neosong.study.exception.ApiException;
import cn.neosong.study.infrastructure.Database;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@EnabledIfEnvironmentVariable(named = "JAVA_STUDY_ARK_LIVE", matches = "true")
class ArkLiveStudyIT {
    private static final String ARK_URL = "https://ark.cn-beijing.volces.com/api/v3";
    private static final String MODEL = "doubao-seed-2-1-lite-260915";
    private static final LocalDate START = LocalDate.of(2026, 12, 14);
    private static final LocalDate EXAM = LocalDate.of(2026, 12, 25);
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final int LIMIT = 9;

    @TempDir(cleanup = CleanupMode.ON_SUCCESS) Path directory;
    private ConfigurableApplicationContext application;
    private MockMvc http;
    private ObjectMapper json;
    private Meter model;
    private AdjustableClock clock;
    private String stage = "configuration";

    @TestConfiguration(proxyBeanMethods = false)
    static class LiveBeans {
        @Bean @Primary
        Meter meteredClient(@Qualifier("studyChatModel") ChatModel client,
                            @Value("${live.request-limit}") int limit) {
            return new Meter(client, limit);
        }

        @Bean @Primary
        AdjustableClock acceptanceClock(@Value("${live.business-date}") String date) {
            return new AdjustableClock(LocalDate.parse(date));
        }
    }

    @Test
    void executesPhaseOneAgainstArk() throws Exception {
        checkConfiguration();
        start(START, LIMIT);
        Meter calls = model;
        try {
            exercise(calls);
        } finally {
            report(calls);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "JAVA_STUDY_ARK_RESUME_DIR", matches = ".+")
    void resumesReplanFromConfirmedFixture() throws Exception {
        checkConfiguration();
        Path source = Path.of(System.getenv("JAVA_STUDY_ARK_RESUME_DIR")).toRealPath();
        Path temp = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
        assertThat(source.getParent()).as("isolated JUnit directory parent").isEqualTo(temp);
        assertThat(source.getFileName().toString()).startsWith("junit-");
        for (String file : List.of("study.db", "schedule.txt", "operations.txt")) {
            Files.copy(source.resolve(file), directory.resolve(file));
        }
        start(START, 3);
        Meter calls = model;
        try {
            JsonNode plans = data(get("/api/plans"));
            assertThat(plans.size()).isEqualTo(1);
            JsonNode plan = plans.get(0);
            assertThat(plan.path("version").asInt()).isEqualTo(2);
            String planPath = "/api/plans/" + id(plan);
            assertThat(data(get(planPath + "/progress")).path("completed").asInt()).isEqualTo(1);
            JsonNode finished = null;
            LocalDate earliestPending = EXAM;
            for (JsonNode task : plan.path("tasks")) {
                if ("COMPLETED".equals(task.path("status").asText())) finished = task;
                else if (date(task).isBefore(earliestPending)) earliestPending = date(task);
            }
            assertThat(finished).isNotNull();
            assertThat(earliestPending.plusDays(1)).isBefore(EXAM);
            checkSchedule(plan);
            clock.set(earliestPending.plusDays(1));
            String session = application.getBean(Database.class).read(c -> {
                try (var sql = c.prepareStatement("SELECT id FROM chat_sessions"); var rows = sql.executeQuery()) {
                    if (!rows.next()) throw new IllegalStateException("Missing acceptance session");
                    String id = rows.getString(1);
                    if (rows.next()) throw new IllegalStateException("Expected one isolated acceptance session");
                    return id;
                }
            });
            replanAndRestart(calls, 0, 0, session, planPath, id(finished));
        } finally {
            report(calls);
        }
    }

    private void checkConfiguration() {
        assertThat(System.getenv("APP_MODEL_BASE_URL")).as("official Ark URL").isEqualTo(ARK_URL);
        assertThat(System.getenv("APP_MODEL_NAME")).as("approved Ark model").isEqualTo(MODEL);
        assertThat(hasCredential()).as("APP_MODEL_API_KEY is configured").isTrue();
    }

    private void report(Meter calls) {
        System.out.printf("ARK_LIVE stage=%s requests=%d responses=%d scheduleToolCalls=%d inputTokens=%d outputTokens=%d responseModels=%s%n",
                stage, calls.requests, calls.responses, calls.scheduleCalls, calls.inputTokens,
                calls.outputTokens, calls.responseModels.stream().distinct().toList());
    }

    private void exercise(Meter calls) throws Exception {
        stage = "missing-information";
        String session = postData("/api/chat/sessions", null).path("sessionId").asText();
        assertThat(session).isNotBlank();
        JsonNode question = postData("/api/chat", Map.of("sessionId", session, "message", "下周考 Java，工作日每天只有45分钟"));
        assertThat(question.path("kind").asText()).isEqualTo("QUESTION");
        assertThat(question.path("missingFields").toString()).contains("examDate", "weekendMinutes");
        calls.check(1, 0);

        stage = "multi-turn-draft";
        JsonNode draft = postData("/api/chat", Map.of("sessionId", session, "message",
                "考试日期是12月25日，12月14日开始，周末每天60分钟。只安排三项任务："
                        + "12月14日复习线程20分钟、12月15日复习集合20分钟、12月16日复习 JDBC 20分钟。其余日期不安排任务。"))
                .path("proposal");
        assertThat(draft.at("/candidate/constraints/weekdayMinutes").asInt()).isEqualTo(45);
        assertThat(draft.at("/candidate/constraints/weekendMinutes").asInt()).isEqualTo(60);
        assertThat(draft.at("/candidate/constraints/examDate").asText()).isEqualTo(EXAM.toString());
        JsonNode draftTasks = draft.path("tasks");
        assertThat(draftTasks.size()).isGreaterThanOrEqualTo(3);
        Map<LocalDate, Integer> minutes = new HashMap<>();
        for (JsonNode task : draftTasks) {
            LocalDate date = date(task);
            assertThat(date).isBetween(START, EXAM.minusDays(1));
            minutes.merge(date, task.path("estimatedMinutes").asInt(), Integer::sum);
            String ref = task.path("sourceRef").asText();
            assertThat(data(get("/api/materials/" + ref)).path("ref").asText()).isEqualTo(ref);
        }
        minutes.forEach((day, used) -> assertThat(used).isLessThanOrEqualTo(day.getDayOfWeek().getValue() < 6 ? 45 : 60));
        calls.check(3, 0);

        stage = "natural-language-edit";
        Move move = availableMove(minutes, draftTasks);
        JsonNode target = move.task();
        LocalDate destination = move.newDate();
        Path schedule = directory.resolve("schedule.txt");
        String originalSchedule = Files.readString(schedule);
        String proposalUrl = "/api/proposals/";
        JsonNode revised = postData(proposalUrl + id(draft) + "/modify", Map.of("sessionId", session, "instruction",
                "只将任务《" + target.path("title").asText() + "》（任务 ID " + id(target) + "）移到 "
                        + destination + "，保留其他任务和全部约束，保持原有任务 ID。"));
        assertThat(date(find(revised.path("tasks"), id(target)))).isEqualTo(destination);
        assertThat(revised.path("tasks").size()).isEqualTo(draftTasks.size());
        for (JsonNode task : draftTasks) {
            if (!id(task).equals(id(target))) assertThat(find(revised.path("tasks"), id(task))).isEqualTo(task);
        }
        assertThat(data(get("/api/plans")).isEmpty()).isTrue();
        assertThat(countPlans()).isZero();
        assertThat(Files.readString(schedule)).isEqualTo(originalSchedule);
        calls.check(4, 0);

        stage = "first-tool-confirmation";
        exchange(post(proposalUrl + id(revised) + "/confirm"), Map.of("sessionId", session, "confirmed", false), 400);
        calls.check(4, 0);
        JsonNode confirmed = confirm(session, id(revised), null);
        JsonNode plan = confirmed.path("plan");
        String planPath = "/api/plans/" + id(plan);
        assertThat(plan.path("version").asInt()).isEqualTo(1);
        assertThat(countPlans()).isEqualTo(1);
        checkSchedule(plan);
        calls.check(6, 1);

        stage = "progress-and-replan-preview";
        JsonNode first = plan.at("/tasks/0");
        JsonNode second = plan.at("/tasks/1");
        data(patch("/api/tasks/" + id(first) + "/complete"));
        clock.set(date(second).plusDays(1));
        replanAndRestart(calls, 6, 1, session, planPath, id(first));
    }

    private void replanAndRestart(Meter calls, int previousRequests, int previousTools, String session,
                                  String planPath, String finishedId) throws Exception {
        stage = "progress-and-replan-preview";
        JsonNode before = data(get(planPath));
        JsonNode frozen = find(before.path("tasks"), finishedId);
        assertThat(frozen.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(data(get(planPath + "/progress")).path("completed").asInt()).isEqualTo(1);
        assertThat(data(get(planPath + "/progress")).path("overdue").asInt()).isPositive();
        Path schedule = directory.resolve("schedule.txt");
        String beforeReplan = Files.readString(schedule);
        JsonNode replan = postData(planPath + "/replan", Map.of("sessionId", session, "instruction",
                "请优先安排逾期任务，在考试前重排全部未完成任务。保持每项名称、用时、出处和 ID。",
                "availability", Map.of("weekdayMinutes", 90, "weekendMinutes", 90)));
        assertThat(replan.path("baseVersion").asInt()).isEqualTo(2);
        assertThat(replan.path("changes").isEmpty()).isFalse();
        assertThat(find(replan.path("tasks"), finishedId)).isEqualTo(frozen);
        assertThat(data(get(planPath))).isEqualTo(before);
        assertThat(Files.readString(schedule)).isEqualTo(beforeReplan);
        calls.check(previousRequests + 1, previousTools);

        stage = "second-tool-confirmation";
        JsonNode replanned = confirm(session, id(replan), 2).path("plan");
        assertThat(replanned.path("version").asInt()).isEqualTo(3);
        assertThat(find(replanned.path("tasks"), finishedId)).isEqualTo(frozen);
        assertThat(replanned.path("tasks").size()).isEqualTo(before.path("tasks").size());
        for (JsonNode old : before.path("tasks")) {
            JsonNode updated = find(replanned.path("tasks"), id(old));
            assertThat(updated.path("title")).isEqualTo(old.path("title"));
            assertThat(updated.path("estimatedMinutes")).isEqualTo(old.path("estimatedMinutes"));
            assertThat(updated.path("sourceRef")).isEqualTo(old.path("sourceRef"));
            if (!id(old).equals(finishedId)) assertThat(date(updated)).isBetween(LocalDate.now(clock), EXAM.minusDays(1));
        }
        checkSchedule(replanned);
        calls.check(previousRequests + 3, previousTools + 1);

        stage = "restart-and-overdue-reminders";
        LocalDate overdueDay = date(replanned.at("/tasks/1")).plusDays(1);
        stop();
        start(overdueDay, 0);
        JsonNode restored = data(get(planPath));
        assertThat(restored.path("version").asInt()).isEqualTo(3);
        assertThat(find(restored.path("tasks"), finishedId)).isEqualTo(frozen);
        assertThat(data(get(planPath + "/progress")).path("completed").asInt()).isEqualTo(1);
        JsonNode reminders = data(get("/api/reminders/overdue"));
        assertThat(reminders.isEmpty()).isFalse();
        for (JsonNode task : reminders) {
            assertThat(id(task)).isNotEqualTo(finishedId);
            assertThat(date(task)).isBefore(overdueDay);
            assertThat(task.path("status").asText()).isEqualTo("PENDING");
            assertThat(Files.readString(directory.resolve("operations.txt")))
                    .contains("OVERDUE_REMINDER\tREMINDER\t" + id(task));
        }
        checkSchedule(restored);
        model.check(0, 0);
        stage = "passed";
    }

    @AfterEach
    void stop() {
        if (application != null) application.close();
    }

    private void start(LocalDate businessDate, int allowedRequests) {
        application = new SpringApplicationBuilder(StudyApplication.class, LiveBeans.class).run(
                "--server.port=0", "--spring.main.banner-mode=off", "--logging.level.root=WARN",
                "--app.database=" + directory.resolve("study.db"), "--app.schedule=" + directory.resolve("schedule.txt"),
                "--app.operations=" + directory.resolve("operations.txt"), "--app.model.timeout=45s",
                "--live.business-date=" + businessDate, "--live.request-limit=" + allowedRequests);
        http = MockMvcBuilders.webAppContextSetup((WebApplicationContext) application).build();
        model = application.getBean(Meter.class);
        clock = application.getBean(AdjustableClock.class);
        json = application.getBean(ObjectMapper.class);
    }

    private boolean hasCredential() {
        String key = System.getenv("APP_MODEL_API_KEY");
        return key != null && !key.isBlank();
    }

    private JsonNode confirm(String session, String id, Integer version) throws Exception {
        var body = new HashMap<String, Object>(Map.of("sessionId", session, "confirmed", true));
        if (version != null) body.put("baseVersion", version);
        JsonNode response = postData("/api/proposals/" + id + "/confirm", body);
        assertThat(response.path("status").asText()).isEqualTo("APPLIED");
        assertThat(response.path("scheduleSynced").asBoolean()).isTrue();
        return response;
    }

    private void checkSchedule(JsonNode plan) throws Exception {
        String schedule = Files.readString(directory.resolve("schedule.txt"));
        assertThat(schedule.lines().count()).isEqualTo(1 + plan.path("tasks").size());
        for (JsonNode task : plan.path("tasks")) {
            assertThat(schedule).contains(id(plan) + "\t" + id(task) + "\t" + task.path("title").asText() + "\t"
                    + date(task) + "\t" + task.path("estimatedMinutes").asInt() + "\t"
                    + task.path("sourceRef").asText() + "\t" + task.path("status").asText());
        }
        assertThat(data(get("/api/schedule")).path("content").asText()).isEqualTo(schedule);
    }

    private int countPlans() {
        return application.getBean(Database.class).read(c -> {
            try (var sql = c.prepareStatement("SELECT COUNT(*) FROM plans"); var rows = sql.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        });
    }

    private record Move(JsonNode task, LocalDate newDate) {}

    private Move availableMove(Map<LocalDate, Integer> minutes, JsonNode tasks) {
        List<JsonNode> candidates = new ArrayList<>();
        tasks.forEach(candidates::add);
        candidates.sort(java.util.Comparator.comparingInt(task -> task.path("estimatedMinutes").asInt()));
        for (JsonNode task : candidates) {
            for (LocalDate day = START; day.isBefore(EXAM); day = day.plusDays(1)) {
                int limit = day.getDayOfWeek().getValue() < 6 ? 45 : 60;
                if (!day.equals(date(task)) && minutes.getOrDefault(day, 0) + task.path("estimatedMinutes").asInt() <= limit) {
                    return new Move(task, day);
                }
            }
        }
        throw new AssertionError("No task has a valid destination within the approved daily limits");
    }

    private String id(JsonNode node) { return node.path("id").asText(); }

    private LocalDate date(JsonNode node) { return LocalDate.parse(node.path("date").asText()); }

    private JsonNode find(JsonNode array, String id) {
        for (JsonNode node : array) if (id(node).equals(id)) return node;
        throw new AssertionError("Task not retained: " + id);
    }

    private JsonNode postData(String path, Object body) throws Exception {
        return exchange(post(path), body, 200).path("data");
    }

    private JsonNode data(MockHttpServletRequestBuilder request) throws Exception {
        return exchange(request, null, 200).path("data");
    }

    private JsonNode exchange(MockHttpServletRequestBuilder request, Object body, int status) throws Exception {
        if (body != null) request.contentType("application/json").content(json.writeValueAsBytes(body));
        var response = http.perform(request).andReturn().getResponse();
        JsonNode payload = json.readTree(response.getContentAsByteArray());
        assertThat(response.getStatus()).as("%s: %s %s %s", stage, payload.path("code").asText(),
                payload.path("message").asText(), payload.path("details")).isEqualTo(status);
        return payload;
    }

    static final class AdjustableClock extends Clock {
        private final AtomicReference<Instant> value;
        AdjustableClock(LocalDate date) { value = new AtomicReference<>(date.atStartOfDay(SHANGHAI).toInstant()); }
        void set(LocalDate date) { value.set(date.atStartOfDay(SHANGHAI).toInstant()); }
        @Override public ZoneId getZone() { return SHANGHAI; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        @Override public Instant instant() { return value.get(); }
    }

    static final class Meter implements ChatModel {
        private final ChatModel delegate;
        private final int limit;
        private final List<String> responseModels = new ArrayList<>();
        private int requests;
        private int responses;
        private int scheduleCalls;
        private int inputTokens;
        private int outputTokens;
        private boolean failed;

        Meter(ChatModel delegate, int limit) {
            this.delegate = delegate;
            this.limit = limit;
        }

        @Override
        public synchronized ChatResponse doChat(ChatRequest request) {
            if (requests >= limit || failed) throw ApiException.modelUnavailable("联调请求预算已用尽或此前调用失败");
            requests++;
            try {
                var limited = ChatRequest.builder().messages(request.messages()).parameters(request.parameters()
                        .overrideWith(ChatRequestParameters.builder().maxOutputTokens(1400).build())).build();
                ChatResponse response = delegate.chat(limited);
                responses++;
                if (response.modelName() != null) responseModels.add(response.modelName());
                var usage = response.tokenUsage();
                if (usage != null) {
                    if (usage.inputTokenCount() != null) inputTokens += usage.inputTokenCount();
                    if (usage.outputTokenCount() != null) outputTokens += usage.outputTokenCount();
                }
                if (response.aiMessage() != null && response.aiMessage().hasToolExecutionRequests()) {
                    scheduleCalls += (int) response.aiMessage().toolExecutionRequests().stream()
                            .filter(tool -> "writeSchedule".equals(tool.name())).count();
                }
                return response;
            } catch (RuntimeException e) {
                failed = true;
                System.out.printf("ARK_LIVE transportFailure=%s request=%d%n", e.getClass().getSimpleName(), requests);
                throw e;
            }
        }

        void check(int expectedRequests, int expectedToolCalls) {
            assertThat(requests).isEqualTo(expectedRequests);
            assertThat(responses).isEqualTo(expectedRequests);
            assertThat(scheduleCalls).isEqualTo(expectedToolCalls);
        }
    }
}
