package cn.neosong.study.service;

import cn.neosong.study.domain.GoalConstraints;
import cn.neosong.study.exception.ApiException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class GoalValidator {
    public List<String> missingFields(GoalConstraints goal) {
        if (goal == null) return List.of("goal", "startDate", "examDate", "weekdayMinutes", "weekendMinutes");
        List<String> missing = new ArrayList<>();
        if (goal.goal() == null || goal.goal().isBlank()) missing.add("goal");
        if (goal.startDate() == null) missing.add("startDate");
        if (goal.examDate() == null) missing.add("examDate");
        if (goal.weekdayMinutes() == null) missing.add("weekdayMinutes");
        if (goal.weekendMinutes() == null) missing.add("weekendMinutes");
        return missing;
    }

    public GoalConstraints validate(GoalConstraints goal) {
        List<String> missing = missingFields(goal);
        if (!missing.isEmpty()) throw ApiException.validation("请补齐复习目标与可用时间", missing);
        if (goal.startDate().getYear() < 1 || goal.examDate().getYear() > 9999
                || !goal.startDate().isBefore(goal.examDate()) || goal.examDate().isAfter(goal.startDate().plusYears(1))) {
            throw ApiException.validation("开始日期必须早于考试日期，且复习期限最多一年", null);
        }
        validateMinutes(goal.weekdayMinutes(), goal.weekendMinutes());
        List<String> preferences = goal.preferences() == null ? List.of() : goal.preferences();
        if (preferences.size() > 20 || preferences.stream().anyMatch(p -> p == null || p.length() > 500)
                || goal.goal().length() > 500) {
            throw ApiException.validation("目标或偏好内容过长或格式错误", null);
        }
        return new GoalConstraints(goal.goal().strip(), goal.startDate(), goal.examDate(),
                goal.weekdayMinutes(), goal.weekendMinutes(), List.copyOf(preferences));
    }

    public void validateMinutes(Integer weekday, Integer weekend) {
        if (weekday == null || weekend == null || weekday < 0 || weekend < 0 || weekday > 1440 || weekend > 1440) {
            throw ApiException.validation("请分别提供工作日和周末可用分钟数（0–1440）", null);
        }
    }
}
