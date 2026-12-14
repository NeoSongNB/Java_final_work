package cn.neosong.study.repository;

import cn.neosong.study.domain.GoalConstraints;
import cn.neosong.study.domain.Plan;
import cn.neosong.study.infrastructure.Json;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.springframework.stereotype.Repository;

@Repository
public class PlanRepository {
    private final Json json;
    private final TaskRepository tasks;

    public PlanRepository(Json json, TaskRepository tasks) {
        this.json = json;
        this.tasks = tasks;
    }

    public Plan findById(Connection c, String id) throws SQLException {
        try (var query = c.prepareStatement("SELECT * FROM plans WHERE id = ?")) {
            query.setString(1, id);
            try (var row = query.executeQuery()) {
                return row.next() ? map(c, row) : null;
            }
        }
    }

    public List<Plan> list(Connection c) throws SQLException {
        try (var query = c.prepareStatement("SELECT * FROM plans ORDER BY created_at, id");
             var rows = query.executeQuery()) {
            List<Plan> result = new ArrayList<>();
            while (rows.next()) result.add(map(c, rows));
            return result;
        }
    }

    public void save(Connection c, String id, GoalConstraints goal, Instant now) throws SQLException {
        try (var query = c.prepareStatement("""
                INSERT INTO plans(goal,start_date,exam_date,weekday_minutes,weekend_minutes,preferences_json,
                                  id,version,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?,1,?,?)
                """)) {
            bindGoal(query, goal);
            query.setString(7, id);
            query.setString(8, now.toString());
            query.setString(9, now.toString());
            query.executeUpdate();
        }
    }

    public boolean updateIfVersion(Connection c, String id, long version, GoalConstraints goal, Instant now)
            throws SQLException {
        try (var query = c.prepareStatement("""
                UPDATE plans SET goal=?,start_date=?,exam_date=?,weekday_minutes=?,weekend_minutes=?,
                  preferences_json=?,updated_at=?,version=version+1 WHERE id=? AND version=?
                """)) {
            bindGoal(query, goal);
            query.setString(7, now.toString());
            query.setString(8, id);
            query.setLong(9, version);
            return query.executeUpdate() == 1;
        }
    }

    private void bindGoal(java.sql.PreparedStatement query, GoalConstraints goal) throws SQLException {
        query.setString(1, goal.goal());
        query.setString(2, goal.startDate().toString());
        query.setString(3, goal.examDate().toString());
        query.setInt(4, goal.weekdayMinutes());
        query.setInt(5, goal.weekendMinutes());
        query.setString(6, json.write(goal.preferences()));
    }

    private Plan map(Connection c, ResultSet row) throws SQLException {
        String id = row.getString("id");
        var goal = new GoalConstraints(row.getString("goal"), LocalDate.parse(row.getString("start_date")),
                LocalDate.parse(row.getString("exam_date")), row.getInt("weekday_minutes"),
                row.getInt("weekend_minutes"), Arrays.asList(json.read(row.getString("preferences_json"), String[].class)));
        return new Plan(id, goal, row.getLong("version"), tasks.findByPlanId(c, id));
    }
}
