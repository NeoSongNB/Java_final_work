package cn.neosong.study.infrastructure;

import cn.neosong.study.exception.ApiException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.function.Supplier;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class OperationLogService {
    public enum Operation {
        PLAN_GENERATE, PLAN_MODIFY, PLAN_CONFIRM, TASK_COMPLETE, OVERDUE_REMINDER, PLAN_REPLAN, SCHEDULE_SYNC
    }

    private final Path file;
    private final Clock clock;

    public OperationLogService(@Value("${app.operations}") String path, Clock clock) {
        file = Path.of(path).toAbsolutePath().normalize();
        this.clock = clock;
    }

    public synchronized void append(Operation operation, String result, String entityId, String detail) {
        try {
            Files.createDirectories(file.getParent());
            String line = "%s\t%s\t%s\t%s\t%s%n".formatted(OffsetDateTime.now(clock), operation, result,
                    safeId(entityId), detail == null ? "-" : detail);
            Files.writeString(file, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            LoggerFactory.getLogger(getClass()).warn("操作日志写入失败 ({})", e.getClass().getSimpleName());
        }
    }

    public <T> T record(Operation operation, String id, Supplier<T> action) {
        try {
            T result = action.get();
            append(operation, "SUCCESS", id, null);
            return result;
        } catch (RuntimeException failure) {
            append(operation, "FAILED", id, failure instanceof ApiException e ? e.code() : "INTERNAL_ERROR");
            throw failure;
        }
    }

    private String safeId(String id) {
        return id != null && id.matches("[a-fA-F0-9-]{36}") ? id : "-";
    }
}
