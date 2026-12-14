package cn.neosong.study.domain;

import java.util.List;

public record Plan(String id, GoalConstraints constraints, long version, List<Task> tasks) {}
