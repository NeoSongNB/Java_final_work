package cn.neosong.study.repository;

import cn.neosong.study.domain.Task;
import java.sql.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Repository;

@Repository
public class TaskRepository {
    public record Entry(String planId, Task task) {}

    public List<Task> findByPlanId(Connection c, String id) throws SQLException {
        return list(c, "SELECT * FROM tasks WHERE plan_id=? ORDER BY task_date,id", id).stream()
                .map(Entry::task).toList();
    }

    public Entry findById(Connection c, String id) throws SQLException {
        var rows = list(c, "SELECT * FROM tasks WHERE id=?", id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public List<Entry> findOverdue(Connection c, LocalDate today) throws SQLException {
        return list(c, "SELECT * FROM tasks WHERE status='PENDING' AND task_date < ? ORDER BY task_date,id",
                today.toString());
    }

    public void insert(Connection c, String planId, Task task, Instant now) throws SQLException {
        try (var query = c.prepareStatement("""
                INSERT INTO tasks(title,task_date,estimated_minutes,source_ref,id,plan_id,
                                  status,completed_at,created_at,updated_at)
                VALUES (?,?,?,?,?,?,'PENDING',NULL,?,?)
                """)) {
            bindTask(query, task);
            query.setString(5, task.id());
            query.setString(6, planId);
            query.setString(7, now.toString());
            query.setString(8, now.toString());
            query.executeUpdate();
        }
    }

    public void update(Connection c, String planId, Task task, Instant now) throws SQLException {
        try (var query = c.prepareStatement("""
                UPDATE tasks SET title=?,task_date=?,estimated_minutes=?,source_ref=?,updated_at=?
                WHERE id=? AND plan_id=? AND status='PENDING'
                """)) {
            bindTask(query, task);
            query.setString(5, now.toString());
            query.setString(6, task.id());
            query.setString(7, planId);
            requireOne(query);
        }
    }

    public void deletePending(Connection c, String planId, String id) throws SQLException {
        try (var query = c.prepareStatement("DELETE FROM tasks WHERE id=? AND plan_id=? AND status='PENDING'")) {
            query.setString(1, id);
            query.setString(2, planId);
            requireOne(query);
        }
    }

    public void markCompleted(Connection c, String id, Instant now) throws SQLException {
        try (var query = c.prepareStatement("""
                UPDATE tasks SET status='COMPLETED',completed_at=?,updated_at=?
                WHERE id=? AND status='PENDING'
                """)) {
            query.setString(1, now.toString());
            query.setString(2, now.toString());
            query.setString(3, id);
            requireOne(query);
        }
    }

    private List<Entry> list(Connection c, String sql, String parameter) throws SQLException {
        try (var query = c.prepareStatement(sql)) {
            query.setString(1, parameter);
            try (var rows = query.executeQuery()) {
                List<Entry> result = new ArrayList<>();
                while (rows.next()) {
                    String completed = rows.getString("completed_at");
                    var task = new Task(rows.getString("id"), rows.getString("title"),
                            LocalDate.parse(rows.getString("task_date")), rows.getInt("estimated_minutes"),
                            rows.getString("source_ref"), Task.Status.valueOf(rows.getString("status")),
                            completed == null ? null : Instant.parse(completed));
                    result.add(new Entry(rows.getString("plan_id"), task));
                }
                return result;
            }
        }
    }

    private void bindTask(PreparedStatement query, Task task) throws SQLException {
        query.setString(1, task.title());
        query.setString(2, task.date().toString());
        query.setInt(3, task.estimatedMinutes());
        query.setString(4, task.sourceRef());
    }

    private void requireOne(PreparedStatement query) throws SQLException {
        if (query.executeUpdate() != 1) throw new SQLException("Expected one matching pending task");
    }
}
