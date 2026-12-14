package cn.neosong.study.service;

import cn.neosong.study.domain.GoalConstraints;
import cn.neosong.study.domain.Proposal.Kind;
import cn.neosong.study.domain.Task;
import cn.neosong.study.exception.ApiException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class PlanValidator {
    private final CourseMaterialService materials;

    public PlanValidator(CourseMaterialService materials) {
        this.materials = materials;
    }

    public List<String> validate(List<Task> candidate, GoalConstraints goal, Kind kind,
                                 List<Task> original, LocalDate today) {
        if (candidate == null || candidate.isEmpty() || candidate.size() > 500) {
            throw ApiException.validation("候选计划需包含 1–500 项任务", null);
        }
        Map<String, Task> oldById = new HashMap<>();
        for (Task task : original) oldById.put(task.id(), task);
        Set<String> seen = new HashSet<>();
        Map<LocalDate, Long> planned = new HashMap<>();
        Map<LocalDate, Long> completed = new HashMap<>();
        for (Task task : candidate) {
            if (task.id() == null || !seen.add(task.id()) || task.title() == null || task.title().isBlank()
                    || task.title().length() > 200 || task.date() == null || task.estimatedMinutes() == null
                    || task.estimatedMinutes() <= 0 || !materials.contains(task.sourceRef())) {
                throw ApiException.validation("任务 ID、标题、日期、用时或资料出处无效", null);
            }
            Task old = oldById.get(task.id());
            if (task.status() == Task.Status.COMPLETED) {
                if (!task.equals(old)) throw ApiException.validation("已完成任务必须完全保留", null);
                completed.merge(task.date(), task.estimatedMinutes().longValue(), Long::sum);
                continue;
            }
            if (task.status() != Task.Status.PENDING || task.completedAt() != null) {
                throw ApiException.validation("候选任务状态无效", null);
            }
            LocalDate firstDay = kind == Kind.REPLAN && today.isAfter(goal.startDate()) ? today : goal.startDate();
            if (task.date().isBefore(firstDay) || !task.date().isBefore(goal.examDate())) {
                throw ApiException.validation("任务日期须在可用起始日与考试日前之间", Map.of("date", task.date()));
            }
            if (kind == Kind.REPLAN && (old == null || !old.moveTo(task.date()).equals(task))) {
                throw ApiException.validation("重排仅允许修改原未完成任务的日期", null);
            }
            planned.merge(task.date(), task.estimatedMinutes().longValue(), Long::sum);
        }
        for (Task old : original) {
            if ((kind == Kind.REPLAN || old.status() == Task.Status.COMPLETED) && !seen.contains(old.id())) {
                throw ApiException.validation("候选方案遗漏必须保留的任务", null);
            }
        }
        for (var entry : planned.entrySet()) {
            LocalDate date = entry.getKey();
            long used = entry.getValue() + completed.getOrDefault(date, 0L);
            if (used > goal.minutesOn(date)) {
                throw ApiException.validation("当天可用时间不足", Map.of(
                        "date", date, "scheduledMinutes", used, "availableMinutes", goal.minutesOn(date)));
            }
        }
        List<String> warnings = new ArrayList<>();
        if (kind == Kind.REPLAN && completed.getOrDefault(today, 0L) > goal.minutesOn(today)) {
            warnings.add("今日已完成用时超过新额度。已完成记录保留，今日不安排额外任务。请明确确认本方案或调高额度。");
        }
        return List.copyOf(warnings);
    }
}
