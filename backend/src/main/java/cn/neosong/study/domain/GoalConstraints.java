package cn.neosong.study.domain;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;

public record GoalConstraints(String goal, LocalDate startDate, LocalDate examDate,
                              Integer weekdayMinutes, Integer weekendMinutes, List<String> preferences) {
    public int minutesOn(LocalDate day) {
        return day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY
                ? weekendMinutes : weekdayMinutes;
    }
}
