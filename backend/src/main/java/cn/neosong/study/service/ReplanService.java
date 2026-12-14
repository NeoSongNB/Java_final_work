package cn.neosong.study.service;

import cn.neosong.study.ai.ModelClient;
import cn.neosong.study.domain.GoalConstraints;
import cn.neosong.study.domain.Proposal;
import cn.neosong.study.domain.Proposal.Candidate;
import cn.neosong.study.domain.Proposal.Kind;
import cn.neosong.study.domain.Task;
import cn.neosong.study.exception.ApiException;
import cn.neosong.study.infrastructure.OperationLogService;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

import static cn.neosong.study.infrastructure.OperationLogService.Operation.PLAN_REPLAN;

@Service
public class ReplanService {
    public record Availability(Integer weekdayMinutes, Integer weekendMinutes) {}
    private final PlanService plans;
    private final ProposalService proposals;
    private final SessionService sessions;
    private final GoalValidator goals;
    private final PlanValidator validator;
    private final ModelClient model;
    private final OperationLogService log;
    private final Clock clock;

    public ReplanService(PlanService plans, ProposalService proposals, SessionService sessions, GoalValidator goals,
                         PlanValidator validator, ModelClient model, OperationLogService log, Clock clock) {
        this.plans = plans;
        this.proposals = proposals;
        this.sessions = sessions;
        this.goals = goals;
        this.validator = validator;
        this.model = model;
        this.log = log;
        this.clock = clock;
    }

    public Proposal preview(String planId, String sessionId, String instruction, Availability availability) {
        return preview(planId, sessionId, instruction, availability, null);
    }

    public Proposal modifyDraft(Proposal draft, String instruction) {
        var goal = draft.candidate().constraints();
        return preview(draft.planId(), draft.sessionId(), instruction,
                new Availability(goal.weekdayMinutes(), goal.weekendMinutes()), draft.id());
    }

    private Proposal preview(String planId, String sessionId, String instruction, Availability availability,
                             String replacesId) {
        return log.record(PLAN_REPLAN, planId, () -> {
            sessions.require(sessionId);
            if (instruction != null && !instruction.isBlank()) PlanService.requireText(instruction, "instruction");
            var plan = plans.get(planId);
            var goal = plan.constraints();
            if (availability != null) {
                goals.validateMinutes(availability.weekdayMinutes(), availability.weekendMinutes());
                goal = new GoalConstraints(goal.goal(), goal.startDate(), goal.examDate(),
                        availability.weekdayMinutes(), availability.weekendMinutes(), goal.preferences());
            }
            LocalDate today = LocalDate.now(clock);
            var completed = plan.tasks().stream().filter(task -> task.status() == Task.Status.COMPLETED).toList();
            var unfinished = plan.tasks().stream().filter(task -> task.status() == Task.Status.PENDING)
                    .map(task -> new ModelClient.UnfinishedTask(task.id(), task.title(), task.date(), task.estimatedMinutes(),
                            task.sourceRef(), task.isOverdueOn(today))).toList();
            var days = availableDays(completed, unfinished, goal, today);
            var output = model.replan(new ModelClient.ReplanInput(today, goal, completed, unfinished, days, instruction));
            var candidate = placements(output, plan.tasks());
            var warnings = validator.validate(candidate, goal, Kind.REPLAN, plan.tasks(), today);
            return proposals.preview(sessionId, replacesId, planId, Kind.REPLAN, plan.version(),
                    new Candidate(goal, candidate, plan.tasks(), "待确认的剩余任务重排", warnings));
        });
    }

    private List<ModelClient.AvailableDay> availableDays(List<Task> completed, List<ModelClient.UnfinishedTask> unfinished,
                                                        GoalConstraints goal, LocalDate today) {
        Map<LocalDate, Long> used = new HashMap<>();
        for (Task task : completed) {
            used.merge(task.date(), task.estimatedMinutes().longValue(), Long::sum);
        }
        long pendingMinutes = unfinished.stream().mapToLong(ModelClient.UnfinishedTask::estimatedMinutes).sum();
        long largest = unfinished.stream().mapToLong(ModelClient.UnfinishedTask::estimatedMinutes).max().orElse(0);
        if (pendingMinutes == 0) throw ApiException.validation("当前计划没有需要重排的未完成任务", null);
        List<ModelClient.AvailableDay> days = new ArrayList<>();
        long total = 0;
        long largestWindow = 0;
        LocalDate start = today.isAfter(goal.startDate()) ? today : goal.startDate();
        for (LocalDate date = start; date.isBefore(goal.examDate()); date = date.plusDays(1)) {
            long free = Math.max(0, goal.minutesOn(date) - used.getOrDefault(date, 0L));
            total += free;
            largestWindow = Math.max(largestWindow, free);
            if (free > 0) days.add(new ModelClient.AvailableDay(date, free));
        }
        if (pendingMinutes > total || largest > largestWindow) {
            throw ApiException.validation("考试前剩余时间不足或单项任务无法放入任何一天，请增加可用时间或明确调整目标范围",
                    Map.of("remainingMinutes", total, "pendingMinutes", pendingMinutes,
                            "largestTaskMinutes", largest, "largestAvailableDayMinutes", largestWindow));
        }
        return List.copyOf(days);
    }

    private List<Task> placements(ModelClient.ReplanOutput output, List<Task> original) {
        if (output == null || output.placements() == null && !output.needsClarification()) {
            throw ApiException.modelError("模型缺少重排结果");
        }
        if (output.needsClarification()) {
            throw ApiException.validation("没有找到可行的重排方案，请调整可用时间或明确缩小目标范围", null);
        }
        Map<String, LocalDate> dates = new HashMap<>();
        for (ModelClient.Placement item : output.placements()) {
            if (item == null || item.taskId() == null || dates.putIfAbsent(item.taskId(),
                    PlanService.parseModelDate(item.date())) != null) {
                throw ApiException.validation("重排结果包含空项或重复任务", null);
            }
        }
        List<Task> candidate = new ArrayList<>();
        for (Task task : original) {
            if (task.status() == Task.Status.COMPLETED) {
                candidate.add(task);
            } else {
                LocalDate date = dates.remove(task.id());
                if (date == null) throw ApiException.validation("重排结果遗漏未完成任务", null);
                candidate.add(task.moveTo(date));
            }
        }
        if (!dates.isEmpty()) throw ApiException.validation("重排结果包含已完成或未知任务", null);
        return List.copyOf(candidate);
    }
}
