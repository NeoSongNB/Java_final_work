package cn.neosong.study.infrastructure;

import cn.neosong.study.repository.PlanRepository;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import static cn.neosong.study.infrastructure.OperationLogService.Operation.SCHEDULE_SYNC;

@Component
public class CalendarFileService {
    public record Schedule(String content, boolean synced, String message) {}

    private static final String HEADER = "planId\ttaskId\ttitle\tdate\testimatedMinutes\tsourceRef\tstatus\n";
    private final Path file;
    private final Database database;
    private final PlanRepository plans;
    private final OperationLogService log;

    public CalendarFileService(@Value("${app.schedule}") String path, Database database,
                               PlanRepository plans, OperationLogService log) {
        file = Path.of(path).toAbsolutePath().normalize();
        this.database = database;
        this.plans = plans;
        this.log = log;
    }

    public synchronized Schedule current() {
        String expected = render();
        return status(expected, matches(expected));
    }

    public synchronized Schedule syncFromDatabase() {
        String content;
        try {
            content = render();
        } catch (IllegalStateException e) {
            log.append(SCHEDULE_SYNC, "FAILED", null, "SCHEDULE_DATABASE_READ_FAILED");
            return status("", false);
        }
        Path temporary = null;
        try {
            if (matches(content)) {
                log.append(SCHEDULE_SYNC, "SUCCESS", null, "UP_TO_DATE");
                return status(content, true);
            }
            Files.createDirectories(file.getParent());
            temporary = Files.createTempFile(file.getParent(), ".schedule-", ".tmp");
            Files.writeString(temporary, content, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            log.append(SCHEDULE_SYNC, "SUCCESS", null, null);
            return status(content, true);
        } catch (IOException e) {
            log.append(SCHEDULE_SYNC, "FAILED", null, "SCHEDULE_WRITE_FAILED");
            return status(content, false);
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException e) {
                    log.append(SCHEDULE_SYNC, "FAILED", null, "TEMP_CLEANUP_FAILED");
                }
            }
        }
    }

    private String render() {
        return database.read(c -> {
            var output = new StringBuilder(HEADER);
            for (var plan : plans.list(c)) {
                for (var task : plan.tasks()) {
                    output.append(plan.id()).append('\t').append(task.id()).append('\t')
                            .append(task.title().replaceAll("[\\p{Cntrl}]", " ")).append('\t')
                            .append(task.date()).append('\t').append(task.estimatedMinutes()).append('\t')
                            .append(task.sourceRef()).append('\t').append(task.status()).append('\n');
                }
            }
            return output.toString();
        });
    }

    private Schedule status(String content, boolean synced) {
        return new Schedule(content, synced, synced ? "日程已同步" : "日程文件同步失败或未完成，可重试");
    }

    private boolean matches(String expected) {
        try {
            return Files.isRegularFile(file) && expected.equals(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return false;
        }
    }
}
