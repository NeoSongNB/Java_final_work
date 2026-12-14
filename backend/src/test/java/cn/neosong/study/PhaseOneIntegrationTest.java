package cn.neosong.study;

import cn.neosong.study.exception.ApiException;
import cn.neosong.study.infrastructure.Database;
import cn.neosong.study.tool.CalendarTool;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

class PhaseOneIntegrationTest {
    private static final String THREAD = "JAVA-THREAD-01";
    private static final String REVIEW = "JAVA-REVIEW-01";
    private static final String SCHEDULE = "/api/schedule";
    private static final String NAMESPACE = "/api/proposals/";
    private static final String MONDAY = "2026-12-14";
    private static final String FRIDAY = "2026-12-18";
    private static final String SATURDAY = "2026-12-19";

    @TempDir Path directory;
    private ConfigurableApplicationContext context;
    private MockMvc mvc;
    private ObjectMapper mapper;
    private ScriptedChatModel model;

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixture {
        @Bean @Primary
        Clock fixedClock() {
            return Clock.fixed(Instant.parse("2026-12-13T16:30:00Z"), ZoneId.of("Asia/Shanghai"));
        }

        @Bean @Primary
        ScriptedChatModel fixtureModel() {
            return new ScriptedChatModel();
        }
    }

    @BeforeEach
    void start() {
        context = new SpringApplicationBuilder(StudyApplication.class, Fixture.class).run(
                "--server.port=0", "--spring.main.banner-mode=off",
                "--logging.level.root=WARN", "--logging.level.cn.neosong.study.service.ReminderService=INFO",
                "--app.database=" + directory.resolve("study.db"),
                "--app.schedule=" + directory.resolve("schedule.txt"),
                "--app.operations=" + directory.resolve("operations.txt"));
        mvc = MockMvcBuilders.webAppContextSetup((WebApplicationContext) context).build();
        mapper = context.getBean(ObjectMapper.class);
        model = context.getBean(ScriptedChatModel.class);
    }

    @AfterEach
    void stop() {
        if (context != null) context.close();
    }

    @Test
    void teacherCaseOneCollectsConstraintsAcrossRestartAndProducesGroundedPlan() throws Exception {
        String session = session();
        String other = session();
        model.checkAndReply("""
                {"intent":"COLLECT","constraints":{"goal":"Java 考试复习","examDate":"2026-12-21",
                  "weekdayMinutes":45,"weekendMinutes":45},"needsClarification":false}
                """, "2026-12-14", "2026-12-21");
        JsonNode first = chat(session, "下周考 Java，工作日每天只有45分钟");
        assertThat(first.get("kind").asText()).isEqualTo("QUESTION");
        assertThat(strings(first.get("missingFields"))).containsExactly("examDate", "weekendMinutes");

        model.checkAndReply("""
                {"intent":"COLLECT","constraints":{},"needsClarification":false}
                """, "另一会话");
        assertThat(strings(chat(other, "另一会话").path("missingFields"))).contains("goal", "weekdayMinutes");
        model.verifyUsed();

        stop();
        start();
        model.checkAndReply("""
                {"intent":"GENERATE","constraints":{"weekendMinutes":60},"needsClarification":false}
                """, "Java 考试复习", "weekdayMinutes");
        model.checkAndReply(tasksJson(List.of(task("复习线程", MONDAY, 30, THREAD),
                task("周五练习", FRIDAY, 45, REVIEW))), "JAVA-THREAD-01", "Runnable", "2026-12-25", "45",
                "周五考，周末每天60分钟");
        JsonNode reply = chat(session, "周五考，周末每天60分钟");
        assertThat(reply.path("kind").asText()).isEqualTo("PROPOSAL");
        JsonNode proposal = reply.path("proposal");
        assertThat(proposal.at("/candidate/constraints/examDate").asText()).isEqualTo("2026-12-25");
        for (JsonNode item : proposal.path("tasks")) {
            assertThat(item.path("estimatedMinutes").asInt()).isLessThanOrEqualTo(45);
            assertThat(item.path("id").asText()).matches("[a-f0-9-]{36}");
            assertThat(request(get("/api/materials/" + item.path("sourceRef").asText()), 200).path("data")
                    .path("content").asText()).isNotBlank();
        }
        assertThat(request(get("/api/plans"), 200).path("data")).isEmpty();
        model.verifyUsed();
    }

    @Test
    void teacherCaseTwoMovesFridayPracticeAndCommitsOnlyThroughAuthorizedTool() throws Exception {
        var session = session();
        JsonNode original = draft(session, task("周五练习", FRIDAY, 35, REVIEW));
        String previous = original.path("proposalId").asText();
        String taskId = original.at("/tasks/0/id").asText();
        String before = Files.readString(directory.resolve("schedule.txt"));
        model.reply("{\"intent\":\"MODIFY\",\"needsClarification\":false}");
        model.checkAndReply(tasksJson(List.of(task(taskId, "周五练习", SATURDAY, 35, REVIEW))),
                taskId, "周五有事，把练习移到周六");
        JsonNode newProposal = chat(session, "周五有事，把练习移到周六").path("proposal");
        String id = newProposal.path("proposalId").asText();
        assertThat(newProposal.at("/changes/0/oldDate").asText()).isEqualTo(FRIDAY);
        assertThat(newProposal.at("/changes/0/newDate").asText()).isEqualTo(SATURDAY);
        assertThat(proposal(previous).path("status").asText()).isEqualTo("SUPERSEDED");
        assertThat(Files.readString(directory.resolve("schedule.txt"))).isEqualTo(before);
        assertThat(request(get("/api/plans"), 200).path("data")).isEmpty();

        assertThatThrownBy(() -> context.getBean(CalendarTool.class).writeSchedule(id))
                .isInstanceOf(ApiException.class).hasMessageContaining("授权");
        assertThat(request(post(NAMESPACE + id + "/confirm"),
                Map.of("sessionId", session, "confirmed", "true"), 400).path("code").asText()).isEqualTo("INVALID_INPUT");
        assertThat(request(post(NAMESPACE + id + "/confirm"),
                Map.of("sessionId", session(), "confirmed", true), 404).path("code").asText()).isEqualTo("NOT_FOUND");
        assertThat(chat(session, "确认").path("kind").asText()).isEqualTo("MESSAGE");
        assertThat(proposal(id).path("status").asText()).isEqualTo("PENDING");

        var applied = confirm(session, id, null);
        assertThat(applied.path("scheduleSynced").asBoolean()).isTrue();
        assertThat(applied.at("/plan/tasks/0/id").asText()).isEqualTo(taskId);
        assertThat(applied.at("/plan/tasks/0/date").asText()).isEqualTo(SATURDAY);
        String after = Files.readString(directory.resolve("schedule.txt"));
        assertThat(after).contains(taskId, SATURDAY).doesNotContain(FRIDAY);

        assertThat(postConfirm(session, id, null, 200).path("data").path("alreadyApplied").asBoolean()).isTrue();
        assertThat(Files.readString(directory.resolve("schedule.txt"))).isEqualTo(after);
        assertThat(request(get("/api/plans"), 200).path("data").size()).isEqualTo(1);
        model.verifyUsed();
    }

    @Test
    void teacherCaseThreeRestoresCompletionAndRemindsOnlyPastPendingTasks() throws Exception {
        String session = session();
        JsonNode created = draft(session, task("历史已完成", "2026-12-11", 15, THREAD),
                task("历史未完成", "2026-12-12", 20, REVIEW), task("今日任务", MONDAY, 30, REVIEW));
        JsonNode plan = confirm(session, created.path("proposalId").asText(), null).path("plan");
        String planId = plan.path("id").asText();
        String completeId = find(plan.path("tasks"), "历史已完成").path("id").asText();
        String overdueId = find(plan.path("tasks"), "历史未完成").path("id").asText();

        JsonNode completion = request(patch("/api/tasks/" + completeId + "/complete"), 200).path("data");
        assertThat(completion.path("planVersion").asInt()).isEqualTo(2);
        assertThat(request(patch("/api/tasks/" + completeId + "/complete"), 200).at("/data/planVersion").asInt()).isEqualTo(2);
        assertThat(request(patch("/api/tasks/" + completeId + "/complete"), 200).at("/data/alreadyCompleted").asBoolean()).isTrue();
        assertThat(request(get("/api/plans/" + planId + "/progress"), 200).at("/data/overdue").asInt()).isEqualTo(1);
        assertThat(request(get("/api/plans/" + planId + "/tasks").param("status", "PENDING").param("overdue", "true"),
                200).at("/data/0/id").asText()).isEqualTo(overdueId);
        model.verifyUsed();
        stop();
        start();

        JsonNode recovered = request(get("/api/plans/" + planId), 200).at("/data/tasks");
        assertThat(find(recovered, "历史已完成").path("completedAt").asText())
                .isEqualTo("2026-12-13T16:30:00Z");
        assertThat(find(recovered, "历史已完成").path("status").asText()).isEqualTo("COMPLETED");
        JsonNode reminders = request(get("/api/reminders/overdue"), 200).path("data");
        assertThat(reminders.size()).isEqualTo(1);
        assertThat(reminders.get(0).path("id").asText()).isEqualTo(overdueId);
        String log = Files.readString(directory.resolve("operations.txt"));
        assertThat(log).contains("TASK_COMPLETE\tSUCCESS\t" + completeId, "OVERDUE_REMINDER\tREMINDER\t" + overdueId);
        assertThat(log).doesNotContain("OVERDUE_REMINDER\tREMINDER\t" + completeId);
    }

    @Test
    void replansOnlyRemainingTasksAndRejectsInsufficientCapacityAndStaleProposals() throws Exception {
        String session = session();
        var draft = draft(session, task("完成一", "2026-12-10", 15, THREAD),
                task("完成二", MONDAY, 30, THREAD), task("逾期", "2026-12-12", 20, REVIEW),
                task("未来", FRIDAY, 25, REVIEW));
        var initial = confirm(session, draft.path("id").asText(), null).path("plan");
        String planId = initial.path("id").asText();
        for (String title : List.of("完成一", "完成二")) {
            request(patch("/api/tasks/" + find(initial.path("tasks"), title).path("id").asText() + "/complete"), 200);
        }
        var official = request(get("/api/plans/" + planId), 200).path("data");
        var overdueId = find(official.path("tasks"), "逾期").path("id").asText();
        var futureId = find(official.path("tasks"), "未来").path("id").asText();
        var previewRoute = "/api/plans/" + planId + "/replan";
        var tooSmall = request(post(previewRoute), Map.of("sessionId", session, "availability",
                Map.of("weekdayMinutes", 0, "weekendMinutes", 0)), 400);
        assertThat(tooSmall.path("code").asText()).isEqualTo("VALIDATION_FAILED");
        assertThat(tooSmall.at("/details/pendingMinutes").asInt()).isEqualTo(45);

        model.reply(placements(overdueId, MONDAY, futureId, "2026-12-16"));
        var overbooked = request(post(previewRoute), Map.of("sessionId", session), 400);
        assertThat(overbooked.at("/details/scheduledMinutes").asInt()).isEqualTo(50);

        model.reply(placements(overdueId, "2026-12-15", overdueId, "2026-12-16"));
        assertThat(request(post(previewRoute), Map.of("sessionId", session), 400).path("message").asText())
                .contains("重复任务");

        String before = Files.readString(directory.resolve("schedule.txt"));
        model.checkAndReply(placements(overdueId, "2026-12-15", futureId, "2026-12-16"),
                "完成一", "完成二", "availableDays", "availableMinutes", "originalDate", overdueId, futureId);
        var preview = request(post(previewRoute), Map.of("sessionId", session, "availability",
                Map.of("weekdayMinutes", 25, "weekendMinutes", 60)), 200).path("data");
        assertThat(preview.at("/validation/warnings/0").asText()).contains("今日已完成用时超过新额度");
        assertThat(preview.at("/beforeSummary/completed").asInt()).isEqualTo(2);
        assertThat(preview.at("/afterSummary/overdue").asInt()).isZero();
        assertThat(request(get("/api/plans/" + planId), 200).path("data")).isEqualTo(official);
        assertThat(Files.readString(directory.resolve("schedule.txt"))).isEqualTo(before);
        assertThat(preview.path("changes").size()).isEqualTo(2);

        var plan = confirm(session, preview.path("id").asText(), 3L).path("plan");
        for (String title : List.of("完成一", "完成二")) {
            assertThat(find(plan.path("tasks"), title)).isEqualTo(find(official.path("tasks"), title));
        }
        assertThat(find(plan.path("tasks"), "逾期").path("id").asText()).isEqualTo(overdueId);
        assertThat(find(plan.path("tasks"), "逾期").path("date").asText()).isEqualTo("2026-12-15");
        assertThat(Files.readString(directory.resolve("schedule.txt"))).contains(overdueId, "2026-12-15");

        model.reply(placements(overdueId, "2026-12-16", futureId, "2026-12-17"));
        var stale = request(post(previewRoute), Map.of("sessionId", session), 200).path("data");
        request(patch("/api/tasks/" + overdueId + "/complete"), 200);
        var failure = postConfirm(session, stale.path("id").asText(), 4L, 409);
        assertThat(failure.path("code").asText()).isEqualTo("STALE_PROPOSAL");
        assertThat(request(get("/api/plans/" + planId), 200).at("/data/version").asInt()).isEqualTo(5);
        model.verifyUsed();
    }

    @Test
    void rejectsInvalidModelJsonUnknownRefAndOverflowWithoutStoringDraft() throws Exception {
        String session = session();
        model.reply("{not valid");
        assertThat(request(post("/api/plans/drafts"), draftBody(session), 502).path("code").asText()).isEqualTo("MODEL_ERROR");
        model.reply(tasksJson(List.of(task("虚构出处", MONDAY, 25, "INVALID"))));
        assertThat(request(post("/api/plans/drafts"), draftBody(session), 400).path("code").asText()).isEqualTo("VALIDATION_FAILED");
        model.reply(tasksJson(List.of(task("训练一", MONDAY, 30, REVIEW), task("训练二", MONDAY, 30, THREAD))));
        assertThat(request(post("/api/plans/drafts"), draftBody(session), 400).at("/details/scheduledMinutes").asInt())
                .isEqualTo(60);
        assertThat(tableCount("proposals")).isZero();
        assertThat(tableCount("plans")).isZero();
        model.verifyUsed();
    }

    @Test
    void mapsModelTimeoutAndRateLimitAndLeavesNoPlan() throws Exception {
        String session = session();
        model.fail(new RuntimeException(new java.net.http.HttpTimeoutException("fixture timeout")));
        assertThat(request(post("/api/plans/drafts"), draftBody(session), 503).path("code").asText())
                .isEqualTo("MODEL_UNAVAILABLE");
        model.fail(new dev.langchain4j.exception.RateLimitException("fixture rate limit"));
        assertThat(request(post("/api/plans/drafts"), draftBody(session), 503).path("code").asText())
                .isEqualTo("MODEL_UNAVAILABLE");
        model.verifyUsed();
        assertThat(tableCount("plans")).isZero();
        assertThat(tableCount("proposals")).isZero();
    }

    @Test
    void rejectingAndEditingFormalPlanProtectCompletedTasks() throws Exception {
        String session = session();
        JsonNode draft = draft(session, task("复习线程", MONDAY, 30, THREAD), task("练习", FRIDAY, 25, REVIEW));
        String id = draft.path("id").asText();
        var plan = confirm(session, id, null).path("plan");
        var planId = plan.path("id").asText();
        var finishedId = find(plan.path("tasks"), "复习线程").path("id").asText();
        var pendingId = find(plan.path("tasks"), "练习").path("id").asText();
        request(patch("/api/tasks/" + finishedId + "/complete"), 200);
        String path = "/api/plans/" + planId + "/modify";

        model.reply(tasksJson(List.of(task(pendingId, "练习", SATURDAY, 25, REVIEW))));
        assertThat(request(post(path), Map.of("sessionId", session, "instruction", "移动练习"), 400).path("code").asText())
                .isEqualTo("VALIDATION_FAILED");

        model.reply(tasksJson(List.of(task(finishedId, "复习线程", MONDAY, 30, THREAD),
                task(pendingId, "练习", SATURDAY, 25, REVIEW))));
        JsonNode update = request(post(path), Map.of("sessionId", session, "instruction", "把练习挪到周六"), 200).path("data");
        assertThat(update.at("/changes/0/taskId").asText()).isEqualTo(pendingId);
        assertThat(update.path("kind").asText()).isEqualTo("UPDATE");
        var updateId = update.path("id").asText();
        request(post(NAMESPACE + updateId + "/reject"), Map.of("sessionId", session), 200);
        assertThat(proposal(updateId).path("status").asText()).isEqualTo("REJECTED");
        assertThat(postConfirm(session, updateId, 2L, 409).path("code").asText()).isEqualTo("INVALID_STATE");
        JsonNode actual = request(get("/api/plans/" + planId), 200).path("data");
        assertThat(actual.path("version").asInt()).isEqualTo(2);
        assertThat(find(actual.path("tasks"), "练习").path("date").asText()).isEqualTo(FRIDAY);
        model.verifyUsed();
    }

    @Test
    void wrongToolIdAndMissingToolCallCannotCommit() throws Exception {
        String session = session();
        String id = draft(session, task("练习", FRIDAY, 25, REVIEW)).path("id").asText();
        model.reply("已经完成");
        assertThat(postConfirm(session, id, null, 502).path("code").asText()).isEqualTo("MODEL_ERROR");
        model.tool("wrong-id");
        assertThat(postConfirm(session, id, null, 409).path("code").asText()).isEqualTo("INVALID_STATE");
        assertThat(proposal(id).path("status").asText()).isEqualTo("PENDING");
        assertThat(tableCount("plans")).isZero();
        model.verifyUsed();
    }

    @Test
    void scheduleWriteFailureIsRecoverableWithoutDuplicateTasks() throws Exception {
        String session = session();
        String id = draft(session, task("练习", FRIDAY, 25, REVIEW)).path("id").asText();
        Path schedule = directory.resolve("schedule.txt");
        Files.delete(schedule);
        Files.createDirectory(schedule);
        Files.writeString(schedule.resolve("placeholder"), "fixture");
        JsonNode failed = confirm(session, id, null);
        assertThat(failed.path("scheduleSynced").asBoolean()).isFalse();
        assertThat(failed.path("status").asText()).isEqualTo("APPLIED");
        assertThat(failed.path("message").asText()).contains("日程同步失败");
        assertThat(request(get(SCHEDULE), 200).at("/data/synced").asBoolean()).isFalse();
        assertThat(tableCount("tasks")).isEqualTo(1);

        Files.delete(schedule.resolve("placeholder"));
        Files.delete(schedule);
        JsonNode recovery = request(post(SCHEDULE + "/sync"), 200).path("data");
        assertThat(recovery.path("synced").asBoolean()).isTrue();
        assertThat(Files.readString(schedule)).contains(failed.at("/plan/tasks/0/id").asText());
        Files.write(schedule, new byte[]{(byte) 0xFF});
        assertThat(request(post(SCHEDULE + "/sync"), 200).at("/data/synced").asBoolean()).isTrue();
        assertThat(tableCount("tasks")).isEqualTo(1);
        model.verifyUsed();
        Files.delete(schedule);
        stop();
        start();
        assertThat(request(get(SCHEDULE), 200).at("/data/synced").asBoolean()).isTrue();
        assertThat(Files.readString(schedule)).contains(failed.at("/plan/tasks/0/id").asText());
    }

    @Test
    void sqliteEnablesForeignKeysAndRollsBackWholeTransaction() {
        Database database = context.getBean(Database.class);
        assertThatThrownBy(() -> database.transaction(c -> {
            try (var session = c.prepareStatement("INSERT INTO chat_sessions VALUES('x','{}','now','now')");
                 var proposal = c.prepareStatement("""
                         INSERT INTO proposals VALUES('p','missing',NULL,'CREATE',NULL,'{}','PENDING','now',NULL)
                         """)) {
                session.executeUpdate();
                proposal.executeUpdate();
            }
            return null;
        })).hasCauseInstanceOf(SQLException.class).hasStackTraceContaining("SQLITE_CONSTRAINT_FOREIGNKEY");
        assertThat(tableCount("chat_sessions")).isZero();
        assertThat(tableCount("proposals")).isZero();
    }

    private int tableCount(String table) {
        return context.getBean(Database.class).read(c -> {
            try (var statement = c.prepareStatement("SELECT COUNT(*) FROM " + table); var rows = statement.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        });
    }

    private JsonNode chat(String session, String message) throws Exception {
        return request(post("/api/chat"), Map.of("sessionId", session, "message", message), 200).path("data");
    }

    private String session() throws Exception {
        return request(post("/api/chat/sessions"), 200).at("/data/sessionId").asText();
    }

    private JsonNode proposal(String id) throws Exception {
        return request(get(NAMESPACE + id), 200).path("data");
    }

    @SafeVarargs
    private final JsonNode draft(String session, Map<String, Object>... tasks) throws Exception {
        model.reply(tasksJson(List.of(tasks)));
        return request(post("/api/plans/drafts"), draftBody(session), 200).path("data");
    }

    private Map<String, Object> draftBody(String session) {
        return Map.of("sessionId", session, "constraints", Map.of("goal", "复习 Java",
                "startDate", "2026-12-10", "examDate", "2026-12-20", "weekdayMinutes", 45, "weekendMinutes", 60));
    }

    private Map<String, Object> task(String title, String date, int minutes, String ref) {
        return Map.of("title", title, "date", date, "estimatedMinutes", minutes, "sourceRef", ref);
    }

    private Map<String, Object> task(String id, String title, String date, int minutes, String ref) {
        var task = new java.util.HashMap<>(task(title, date, minutes, ref));
        task.put("id", id);
        return task;
    }

    private String tasksJson(List<Map<String, Object>> tasks) throws Exception {
        return mapper.writeValueAsString(Map.of("tasks", tasks, "needsClarification", false));
    }

    private String placements(String first, String firstDate, String second, String secondDate) throws Exception {
        return mapper.writeValueAsString(Map.of("placements", List.of(Map.of("taskId", first, "date", firstDate),
                Map.of("taskId", second, "date", secondDate)), "needsClarification", false));
    }

    private JsonNode confirm(String session, String id, Long version) throws Exception {
        model.tool(id);
        return postConfirm(session, id, version, 200).path("data");
    }

    private JsonNode postConfirm(String session, String id, Long version, int status) throws Exception {
        var body = new java.util.HashMap<String, Object>(Map.of("sessionId", session, "confirmed", true));
        if (version != null) body.put("baseVersion", version);
        return request(post(NAMESPACE + id + "/confirm"), body, status);
    }

    private JsonNode request(MockHttpServletRequestBuilder request, Object body, int status) throws Exception {
        return request(request.contentType("application/json").content(mapper.writeValueAsBytes(body)), status);
    }

    private JsonNode request(MockHttpServletRequestBuilder request, int status) throws Exception {
        var response = mvc.perform(request).andReturn().getResponse();
        String body = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(response.getStatus()).as("%s response: %s", request, body).isEqualTo(status);
        return mapper.readTree(body);
    }

    private JsonNode find(JsonNode array, String title) {
        for (JsonNode item : array) if (title.equals(item.path("title").asText())) return item;
        throw new AssertionError("Missing task " + title);
    }

    private List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asText()));
        return values;
    }
}
