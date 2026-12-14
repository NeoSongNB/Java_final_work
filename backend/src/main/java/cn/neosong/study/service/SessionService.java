package cn.neosong.study.service;

import cn.neosong.study.domain.GoalConstraints;
import cn.neosong.study.exception.ApiException;
import cn.neosong.study.infrastructure.Database;
import cn.neosong.study.repository.SessionRepository;
import cn.neosong.study.repository.SessionRepository.Context;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class SessionService {
    private final Database database;
    private final SessionRepository sessions;
    private final Clock clock;

    public SessionService(Database database, SessionRepository sessions, Clock clock) {
        this.database = database;
        this.sessions = sessions;
        this.clock = clock;
    }

    public String create() {
        String id = UUID.randomUUID().toString();
        database.transaction(c -> {
            sessions.saveContext(c, id, new Context(null, null, null, null), clock.instant());
            return null;
        });
        return id;
    }

    public Context require(String id) {
        if (id == null || id.isBlank()) throw ApiException.invalid("sessionId 必填");
        return database.read(c -> require(c, id));
    }

    Context require(Connection c, String id) throws SQLException {
        Context context = sessions.findById(c, id);
        if (context == null) throw ApiException.notFound("会话");
        return context;
    }

    void rememberConstraints(String id, GoalConstraints goal, String planId, LocalDate examWindowStart) {
        database.transaction(c -> {
            var context = require(c, id);
            sessions.saveContext(c, id, new Context(goal, planId == null ? context.activePlanId() : planId,
                    context.lastProposalId(), examWindowStart), clock.instant());
            return null;
        });
    }

    void save(Connection c, String id, GoalConstraints goal, String planId, String proposalId) throws SQLException {
        LocalDate examWindowStart = require(c, id).examWindowStart();
        sessions.saveContext(c, id, new Context(goal, planId, proposalId, examWindowStart), clock.instant());
    }
}
