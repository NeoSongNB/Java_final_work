package cn.neosong.study.domain;

import java.time.Instant;
import java.time.LocalDate;

public record Task(String id, String title, LocalDate date, Integer estimatedMinutes, String sourceRef,
                   Status status, Instant completedAt) {
    public enum Status { PENDING, COMPLETED }

    public boolean isOverdueOn(LocalDate today) {
        return status == Status.PENDING && date.isBefore(today);
    }

    public Task moveTo(LocalDate date) {
        return new Task(id, title, date, estimatedMinutes, sourceRef, status, completedAt);
    }
}
