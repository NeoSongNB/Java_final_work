package cn.neosong.study.dto;

import cn.neosong.study.domain.GoalConstraints;
import cn.neosong.study.domain.Plan;
import cn.neosong.study.domain.Proposal;
import cn.neosong.study.domain.Task;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class Views {
    private Views() {}

    public record TaskView(String id, String planId, String title, LocalDate date, Integer estimatedMinutes,
                           String sourceRef, Task.Status status, Instant completedAt, boolean overdue) {
        public static TaskView of(String planId, Task task, LocalDate today) {
            return new TaskView(task.id(), planId, task.title(), task.date(), task.estimatedMinutes(),
                    task.sourceRef(), task.status(), task.completedAt(), task.isOverdueOn(today));
        }
    }

    public record PlanDetail(String id, String goal, LocalDate startDate, LocalDate examDate,
                             Integer weekdayMinutes, Integer weekendMinutes, List<String> preferences,
                             long version, List<TaskView> tasks) {
        public static PlanDetail of(Plan plan, LocalDate today) {
            var goal = plan.constraints();
            return new PlanDetail(plan.id(), goal.goal(), goal.startDate(), goal.examDate(), goal.weekdayMinutes(),
                    goal.weekendMinutes(), goal.preferences(), plan.version(),
                    plan.tasks().stream().map(task -> TaskView.of(plan.id(), task, today)).toList());
        }
    }

    public record Progress(long total, long completed, long pending, long overdue, double completionRate) {
        public static Progress of(List<Task> tasks, LocalDate today) {
            long completed = tasks.stream().filter(t -> t.status() == Task.Status.COMPLETED).count();
            long overdue = tasks.stream().filter(t -> t.isOverdueOn(today)).count();
            return new Progress(tasks.size(), completed, tasks.size() - completed, overdue,
                    tasks.isEmpty() ? 0 : (double) completed / tasks.size());
        }
    }

    public record Change(String taskId, String title, LocalDate oldDate, LocalDate newDate, Integer estimatedMinutes,
                         String type, TaskView before, TaskView after) {}
    public record Validation(boolean valid, List<String> warnings) {}
    public record CandidateView(GoalConstraints constraints, List<TaskView> tasks, String summary) {}

    public record ProposalView(String id, String proposalId, Proposal.Kind kind, String planId, Long baseVersion,
                               Proposal.Status status, CandidateView candidate, List<TaskView> tasks, String summary,
                               List<Change> changes, Progress beforeSummary, Progress afterSummary,
                               Validation validation) {
        public static ProposalView of(Proposal proposal, LocalDate today) {
            var candidate = proposal.candidate();
            var views = candidate.tasks().stream().map(t -> TaskView.of(proposal.planId(), t, today)).toList();
            Map<String, Task> before = new LinkedHashMap<>();
            for (Task task : candidate.beforeTasks()) before.put(task.id(), task);
            List<Change> changes = new ArrayList<>();
            for (Task task : candidate.tasks()) {
                Task previous = before.remove(task.id());
                if (!task.equals(previous)) changes.add(change(proposal.planId(), previous, task, today));
            }
            for (Task removed : before.values()) changes.add(change(proposal.planId(), removed, null, today));
            return new ProposalView(proposal.id(), proposal.id(), proposal.kind(), proposal.planId(), proposal.baseVersion(),
                    proposal.status(), new CandidateView(candidate.constraints(), views, candidate.summary()),
                    views, candidate.summary(), List.copyOf(changes), Progress.of(candidate.beforeTasks(), today),
                    Progress.of(candidate.tasks(), today), new Validation(true, candidate.warnings()));
        }

        private static Change change(String planId, Task before, Task after, LocalDate today) {
            Task main = after == null ? before : after;
            return new Change(main.id(), main.title(), before == null ? null : before.date(),
                    after == null ? null : after.date(), main.estimatedMinutes(),
                    before == null ? "ADDED" : after == null ? "REMOVED" : "UPDATED",
                    before == null ? null : TaskView.of(planId, before, today),
                    after == null ? null : TaskView.of(planId, after, today));
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ChatReply(String kind, String message, List<String> missingFields, ProposalView proposal,
                            PlanDetail plan, Progress progress) {
        public static ChatReply question(String message, List<String> fields) {
            return new ChatReply("QUESTION", message, fields, null, null, null);
        }

        public static ChatReply proposal(ProposalView proposal) {
            return new ChatReply("PROPOSAL", "请查看候选方案，再明确确认或拒绝。", null, proposal, null, null);
        }

        public static ChatReply message(String message) {
            return new ChatReply("MESSAGE", message, null, null, null, null);
        }
    }
}
