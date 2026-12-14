package cn.neosong.study.service;

import cn.neosong.study.dto.Views.TaskView;
import cn.neosong.study.infrastructure.CalendarFileService;
import cn.neosong.study.infrastructure.Database;
import cn.neosong.study.infrastructure.OperationLogService;
import cn.neosong.study.repository.TaskRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Service;

import static cn.neosong.study.infrastructure.OperationLogService.Operation.OVERDUE_REMINDER;

@Service
public class ReminderService implements ApplicationRunner {
    private final Database database;
    private final TaskRepository tasks;
    private final CalendarFileService schedule;
    private final OperationLogService log;
    private final Clock clock;

    public ReminderService(Database database, TaskRepository tasks, CalendarFileService schedule,
                           OperationLogService log, Clock clock) {
        this.database = database;
        this.tasks = tasks;
        this.schedule = schedule;
        this.log = log;
        this.clock = clock;
    }

    public List<TaskView> findOverdue(LocalDate today) {
        return log.record(OVERDUE_REMINDER, null, () -> database.read(c -> tasks.findOverdue(c, today).stream()
                .map(entry -> TaskView.of(entry.planId(), entry.task(), today)).toList()));
    }

    public List<TaskView> findOverdue() {
        return findOverdue(LocalDate.now(clock));
    }

    @Override
    public void run(ApplicationArguments args) {
        schedule.syncFromDatabase();
        for (TaskView task : findOverdue()) {
            LoggerFactory.getLogger(getClass()).info("逾期任务 {} {} {}", task.id(), task.date(),
                    task.title().replaceAll("[\\p{Cntrl}]", " "));
            log.append(OVERDUE_REMINDER, "REMINDER", task.id(), task.date().toString());
        }
    }
}
