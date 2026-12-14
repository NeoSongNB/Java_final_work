package cn.neosong.study.domain;

import java.util.List;

public record Proposal(String id, String sessionId, String planId, Kind kind, Long baseVersion,
                       Candidate candidate, Status status) {
    public enum Kind { CREATE, UPDATE, REPLAN }
    public enum Status { PENDING, APPLIED, REJECTED, SUPERSEDED }

    public record Candidate(GoalConstraints constraints, List<Task> tasks, List<Task> beforeTasks,
                            String summary, List<String> warnings) {}
}
