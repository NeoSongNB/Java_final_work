package cn.neosong.study.repository;

import cn.neosong.study.domain.Proposal;
import cn.neosong.study.domain.Proposal.Status;
import cn.neosong.study.infrastructure.Json;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import org.springframework.stereotype.Repository;

@Repository
public class ProposalRepository {
    private final Json json;

    public ProposalRepository(Json json) {
        this.json = json;
    }

    public void create(Connection c, Proposal proposal, Instant now) throws SQLException {
        try (var query = c.prepareStatement("""
                INSERT INTO proposals(id,session_id,plan_id,kind,base_version,candidate_json,status,created_at)
                VALUES(?,?,?,?,?,?,'PENDING',?)
                """)) {
            query.setString(1, proposal.id());
            query.setString(2, proposal.sessionId());
            query.setString(3, proposal.planId());
            query.setString(4, proposal.kind().name());
            query.setObject(5, proposal.baseVersion());
            query.setString(6, json.write(proposal.candidate()));
            query.setString(7, now.toString());
            query.executeUpdate();
        }
    }

    public Proposal findById(Connection c, String id) throws SQLException {
        return find(c, "SELECT * FROM proposals WHERE id=?", id);
    }

    public Proposal findPendingForSession(Connection c, String id) throws SQLException {
        return find(c, "SELECT * FROM proposals WHERE session_id=? AND status='PENDING'", id);
    }

    public boolean changeStatus(Connection c, String id, Status status, String planId, Instant now) throws SQLException {
        try (var query = c.prepareStatement("""
                UPDATE proposals SET status=?,plan_id=?,resolved_at=? WHERE id=? AND status='PENDING'
                """)) {
            query.setString(1, status.name());
            query.setString(2, planId);
            query.setString(3, now.toString());
            query.setString(4, id);
            return query.executeUpdate() == 1;
        }
    }

    private Proposal find(Connection c, String sql, String id) throws SQLException {
        try (var query = c.prepareStatement(sql)) {
            query.setString(1, id);
            try (var row = query.executeQuery()) {
                if (!row.next()) return null;
                long version = row.getLong("base_version");
                Long baseVersion = row.wasNull() ? null : version;
                return new Proposal(row.getString("id"), row.getString("session_id"), row.getString("plan_id"),
                        Proposal.Kind.valueOf(row.getString("kind")), baseVersion,
                        json.read(row.getString("candidate_json"), Proposal.Candidate.class),
                        Status.valueOf(row.getString("status")));
            }
        }
    }
}
