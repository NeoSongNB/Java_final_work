package cn.neosong.study.controller;

import cn.neosong.study.domain.GoalConstraints;
import cn.neosong.study.domain.Task;
import cn.neosong.study.dto.ApiResponse;
import cn.neosong.study.dto.Views;
import cn.neosong.study.exception.ApiException;
import cn.neosong.study.infrastructure.CalendarFileService;
import cn.neosong.study.service.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class StudyController {
    public record ChatRequest(String sessionId, String message, String planId) {}
    public record DraftRequest(String sessionId, GoalConstraints constraints) {}
    public record ModifyRequest(String sessionId, String instruction) {}
    public record ConfirmRequest(String sessionId, JsonNode confirmed, Long baseVersion) {}
    public record SessionRequest(String sessionId) {}
    public record ReplanRequest(String sessionId, String instruction, ReplanService.Availability availability) {}

    private final SessionService sessions;
    private final AssistantService assistant;
    private final PlanService plans;
    private final ProposalService proposals;
    private final ConfirmationService confirmations;
    private final TaskService tasks;
    private final ProgressService progress;
    private final ReminderService reminders;
    private final ReplanService replans;
    private final CalendarFileService schedule;
    private final Clock clock;

    public StudyController(SessionService sessions, AssistantService assistant, PlanService plans,
                           ProposalService proposals, ConfirmationService confirmations, TaskService tasks,
                           ProgressService progress, ReminderService reminders, ReplanService replans,
                           CalendarFileService schedule, Clock clock) {
        this.sessions = sessions;
        this.assistant = assistant;
        this.plans = plans;
        this.proposals = proposals;
        this.confirmations = confirmations;
        this.tasks = tasks;
        this.progress = progress;
        this.reminders = reminders;
        this.replans = replans;
        this.schedule = schedule;
        this.clock = clock;
    }

    @PostMapping("/chat/sessions")
    ApiResponse<Map<String, String>> session() {
        return ApiResponse.ok(Map.of("sessionId", sessions.create()));
    }

    @PostMapping("/chat")
    ApiResponse<Views.ChatReply> chat(@RequestBody ChatRequest request) {
        return ApiResponse.ok(assistant.chat(request.sessionId(), request.message(), request.planId()));
    }

    @PostMapping("/plans/drafts")
    ApiResponse<Views.ProposalView> draft(@RequestBody DraftRequest request) {
        return ApiResponse.ok(Views.ProposalView.of(plans.generate(request.sessionId(), request.constraints()), today()));
    }

    @GetMapping("/plans")
    ApiResponse<List<Views.PlanDetail>> plans() {
        LocalDate today = today();
        return ApiResponse.ok(plans.list().stream().map(plan -> Views.PlanDetail.of(plan, today)).toList());
    }

    @GetMapping("/plans/{id}")
    ApiResponse<Views.PlanDetail> plan(@PathVariable String id) {
        return ApiResponse.ok(Views.PlanDetail.of(plans.get(id), today()));
    }

    @PostMapping("/plans/{id}/modify")
    ApiResponse<?> modifyPlan(@PathVariable String id, @RequestBody ModifyRequest request) {
        try {
            return ApiResponse.ok(Views.ProposalView.of(plans.modifyPlan(request.sessionId(), id, request.instruction()), today()));
        } catch (ApiException e) {
            return clarificationOrThrow(e);
        }
    }

    @GetMapping("/proposals/{id}")
    ApiResponse<Views.ProposalView> proposal(@PathVariable String id) {
        return ApiResponse.ok(Views.ProposalView.of(proposals.get(id), today()));
    }

    @PostMapping("/proposals/{id}/modify")
    ApiResponse<?> modifyDraft(@PathVariable String id, @RequestBody ModifyRequest request) {
        try {
            return ApiResponse.ok(Views.ProposalView.of(assistant.modifyDraft(request.sessionId(), id, request.instruction()), today()));
        } catch (ApiException e) {
            return clarificationOrThrow(e);
        }
    }

    @PostMapping("/proposals/{id}/confirm")
    ApiResponse<ConfirmationService.Result> confirm(@PathVariable String id, @RequestBody ConfirmRequest request) {
        boolean confirmed = request.confirmed() != null && request.confirmed().isBoolean()
                && request.confirmed().booleanValue();
        return ApiResponse.ok(confirmations.confirm(id, request.sessionId(), confirmed, request.baseVersion()));
    }

    @PostMapping("/proposals/{id}/reject")
    ApiResponse<Views.ProposalView> reject(@PathVariable String id, @RequestBody SessionRequest request) {
        return ApiResponse.ok(Views.ProposalView.of(proposals.reject(id, request.sessionId()), today()));
    }

    @GetMapping("/plans/{id}/tasks")
    ApiResponse<List<Views.TaskView>> tasks(@PathVariable String id, @RequestParam(required = false) Task.Status status,
                                           @RequestParam(required = false) Boolean overdue) {
        return ApiResponse.ok(tasks.list(id, status, overdue));
    }

    @PatchMapping("/tasks/{id}/complete")
    ApiResponse<TaskService.Completion> complete(@PathVariable String id) {
        return ApiResponse.ok(tasks.complete(id));
    }

    @GetMapping("/plans/{id}/progress")
    ApiResponse<Views.Progress> progress(@PathVariable String id) {
        return ApiResponse.ok(progress.get(id));
    }

    @GetMapping("/reminders/overdue")
    ApiResponse<List<Views.TaskView>> overdue() {
        return ApiResponse.ok(reminders.findOverdue());
    }

    @PostMapping("/plans/{id}/replan")
    ApiResponse<Views.ProposalView> replan(@PathVariable String id, @RequestBody ReplanRequest request) {
        return ApiResponse.ok(Views.ProposalView.of(replans.preview(id, request.sessionId(),
                request.instruction(), request.availability()), today()));
    }

    @GetMapping("/schedule")
    ApiResponse<CalendarFileService.Schedule> schedule() {
        return ApiResponse.ok(schedule.current());
    }

    @PostMapping("/schedule/sync")
    ApiResponse<CalendarFileService.Schedule> sync() {
        return ApiResponse.ok(schedule.syncFromDatabase());
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private ApiResponse<Views.ChatReply> clarificationOrThrow(ApiException e) {
        if (!"CLARIFICATION_NEEDED".equals(e.code())) throw e;
        return ApiResponse.ok(Views.ChatReply.question(e.getMessage(), null));
    }
}
