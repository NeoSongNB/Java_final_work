package cn.neosong.study.repository;

import cn.neosong.study.domain.GoalConstraints;
import cn.neosong.study.infrastructure.Json;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import org.springframework.stereotype.Repository;

@Repository
public class SessionRepository {
    public record Context(GoalConstraints constraints, String activePlanId, String lastProposalId,
                          LocalDate examWindowStart) {}

    private final Json json;

    public SessionRepository(Json json) {
        this.json = json;
    }

    public Context findById(Connection c, String id) throws SQLException {
        try (var query = c.prepareStatement("SELECT context_json FROM chat_sessions WHERE id=?")) {
            query.setString(1, id);
            try (var row = query.executeQuery()) {
                return row.next() ? json.read(row.getString(1), Context.class) : null;
            }
        }
    }

    public void saveContext(Connection c, String id, Context context, Instant now) throws SQLException {
        try (var query = c.prepareStatement("""
                INSERT INTO chat_sessions(id,context_json,created_at,updated_at) VALUES(?,?,?,?)
                ON CONFLICT(id) DO UPDATE SET context_json=excluded.context_json,updated_at=excluded.updated_at
                """)) {
            query.setString(1, id);
            query.setString(2, json.write(context));
            query.setString(3, now.toString());
            query.setString(4, now.toString());
            query.executeUpdate();
        }
    }
}
