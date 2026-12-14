package cn.neosong.study.infrastructure;

import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import org.sqlite.SQLiteConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
public class Database {
    private final Path file;
    private final SQLiteConfig config = new SQLiteConfig();

    public Database(@Value("${app.database}") String path) {
        file = Path.of(path).toAbsolutePath().normalize();
        config.enforceForeignKeys(true);
        config.setBusyTimeout(5000);
        config.setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE);
    }

    @PostConstruct
    public void initialize() throws IOException {
        Files.createDirectories(file.getParent());
        String schema;
        try (var input = new ClassPathResource("schema.sql").getInputStream()) {
            schema = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        transaction(connection -> {
            try (var statement = connection.createStatement()) {
                for (String sql : schema.split(";")) {
                    if (!sql.isBlank()) statement.executeUpdate(sql);
                }
            }
            return null;
        });
    }

    public <T> T read(Work<T> work) {
        try (var connection = open(); var boundary = connection.createStatement()) {
            boundary.execute("BEGIN DEFERRED");
            T result = work.run(connection);
            boundary.execute("COMMIT");
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("SQLite read failed", e);
        }
    }

    public <T> T transaction(Work<T> work) {
        try (Connection connection = open()) {
            connection.setAutoCommit(false);
            try {
                T result = work.run(connection);
                connection.commit();
                return result;
            } catch (RuntimeException | SQLException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollback) {
                    failure.addSuppressed(rollback);
                }
                throw failure;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("SQLite transaction failed", e);
        }
    }

    private Connection open() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + file, config.toProperties());
    }

    @FunctionalInterface
    public interface Work<T> {
        T run(Connection connection) throws SQLException;
    }
}
