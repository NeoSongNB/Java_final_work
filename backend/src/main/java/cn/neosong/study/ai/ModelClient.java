package cn.neosong.study.ai;

import cn.neosong.study.domain.GoalConstraints;
import cn.neosong.study.domain.Task;
import cn.neosong.study.tool.CalendarTool;
import java.time.LocalDate;
import java.util.List;

public interface ModelClient {
    Route route(String sessionId, RouteInput input);
    PlanOutput generate(PlanningInput input);
    PlanOutput modify(PlanningInput input);
    ReplanOutput replan(ReplanInput input);
    void confirm(String proposalId, CalendarTool tool);

    enum Intent { COLLECT, GENERATE, MODIFY, REPLAN, QUERY, OTHER }
    enum Query { PLAN, PROGRESS }

    record RouteInput(LocalDate today, LocalDate nextMonday, LocalDate nextSunday, GoalConstraints knownConstraints,
                      String activePlanId, String pendingProposalId, GoalConstraints targetConstraints, String message) {}

    record ConstraintPatch(String goal, String startDate, String examDate, Integer weekdayMinutes,
                           Integer weekendMinutes, List<String> preferences) {}
    record Route(Intent intent, ConstraintPatch constraints, Query query, boolean needsClarification) {}
    record PlanningInput(LocalDate today, GoalConstraints constraints, List<Task> currentTasks,
                         String instruction, String objective) {}
    record ReplanInput(LocalDate today, GoalConstraints constraints, List<Task> completedTasks,
                       List<UnfinishedTask> unfinishedTasks, List<AvailableDay> availableDays, String instruction) {}
    record UnfinishedTask(String taskId, String title, LocalDate originalDate, int estimatedMinutes,
                          String sourceRef, boolean overdue) {}
    record AvailableDay(LocalDate date, long availableMinutes) {}
    record TaskIdea(String id, String title, String date, Integer estimatedMinutes, String sourceRef) {}
    record PlanOutput(List<TaskIdea> tasks, boolean needsClarification, ConstraintPatch constraints,
                      List<String> removedTaskIds) {}
    record Placement(String taskId, String date) {}
    record ReplanOutput(List<Placement> placements, boolean needsClarification) {}
}
