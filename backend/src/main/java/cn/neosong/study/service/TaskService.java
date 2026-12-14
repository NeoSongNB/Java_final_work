package cn.neosong.study.service;

import cn.neosong.study.domain.Task;
import cn.neosong.study.dto.Views.TaskView;
import cn.neosong.study.exception.ApiException;
import cn.neosong.study.infrastructure.CalendarFileService;
import cn.neosong.study.infrastructure.Database;
import cn.neosong.study.infrastructure.OperationLogService;
import cn.neosong.study.repository.PlanRepository;
import cn.neosong.study.repository.TaskRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Service;

import static cn.neosong.study.infrastructure.OperationLogService.Operation.TASK_COMPLETE;

@Service
public class TaskService {
    public record Completion(TaskView task, long planVersion, boolean alreadyCompleted, boolean scheduleSynced,
                             String message) {}
    private record CompletionWrite(TaskRepository.Entry entry, long version, boolean alreadyCompleted) {}

    private final Database database;
    private final PlanService planService;
    private final PlanRepository plans;
    private final TaskRepository tasks;
    private final CalendarFileService calendar;
    private final OperationLogService log;
    private final Clock clock;

    public TaskService(Database database, PlanService planService, PlanRepository plans, TaskRepository tasks,
                       CalendarFileService calendar, OperationLogService log, Clock clock) {
        this.database = database;
        this.planService = planService;
        this.plans = plans;
        this.tasks = tasks;
        this.calendar = calendar;
        this.log = log;
        this.clock = clock;
    }

    public List<TaskView> list(String planId, Task.Status status, Boolean overdue) {
        LocalDate today = LocalDate.now(clock);
        return planService.get(planId).tasks().stream()
                .filter(task -> status == null || task.status() == status)
                .filter(task -> overdue == null || task.isOverdueOn(today) == overdue)
                .map(task -> TaskView.of(planId, task, today)).toList();
    }

    public Completion complete(String taskId) {
        CompletionWrite committed;
        try {
            committed = database.transaction(c -> {
                var entry = tasks.findById(c, taskId);
                if (entry == null) throw ApiException.notFound("已确认计划中的任务");
                var plan = plans.findById(c, entry.planId());
                if (entry.task().status() == Task.Status.COMPLETED) {
                    return new CompletionWrite(entry, plan.version(), true);
                }
                var now = clock.instant();
                tasks.markCompleted(c, taskId, now);
                if (!plans.updateIfVersion(c, plan.id(), plan.version(), plan.constraints(), now)) {
                    throw ApiException.stale();
                }
                return new CompletionWrite(tasks.findById(c, taskId), plan.version() + 1, false);
            });
        } catch (RuntimeException failure) {
            log.append(TASK_COMPLETE, "FAILED", taskId, failure instanceof ApiException e ? e.code() : "INTERNAL_ERROR");
            throw failure;
        }
        boolean synced = calendar.syncFromDatabase().synced();
        log.append(TASK_COMPLETE, synced ? "SUCCESS" : "PARTIAL", taskId, synced ? null : "SCHEDULE_WRITE_FAILED");
        var entry = committed.entry();
        return new Completion(TaskView.of(entry.planId(), entry.task(), LocalDate.now(clock)), committed.version(),
                committed.alreadyCompleted(), synced, synced ? "任务已完成" : "任务已完成、日程同步失败");
    }
}
