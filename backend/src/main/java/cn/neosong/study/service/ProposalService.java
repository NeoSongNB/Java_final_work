package cn.neosong.study.service;

import cn.neosong.study.domain.Plan;
import cn.neosong.study.domain.Proposal;
import cn.neosong.study.domain.Proposal.Candidate;
import cn.neosong.study.domain.Proposal.Kind;
import cn.neosong.study.domain.Proposal.Status;
import cn.neosong.study.domain.Task;
import cn.neosong.study.exception.ApiException;
import cn.neosong.study.infrastructure.Database;
import cn.neosong.study.repository.PlanRepository;
import cn.neosong.study.repository.ProposalRepository;
import cn.neosong.study.repository.TaskRepository;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class ProposalService {
    private final Database database;
    private final ProposalRepository proposals;
    private final PlanRepository plans;
    private final TaskRepository tasks;
    private final SessionService sessions;
    private final GoalValidator goals;
    private final PlanValidator validator;
    private final Clock clock;

    public ProposalService(Database database, ProposalRepository proposals, PlanRepository plans,
                           TaskRepository tasks, SessionService sessions, GoalValidator goals,
                           PlanValidator validator, Clock clock) {
        this.database = database;
        this.proposals = proposals;
        this.plans = plans;
        this.tasks = tasks;
        this.sessions = sessions;
        this.goals = goals;
        this.validator = validator;
        this.clock = clock;
    }

    public Proposal get(String id) {
        return database.read(c -> require(c, id));
    }

    public Proposal pending(String sessionId) {
        return database.read(c -> proposals.findPendingForSession(c, sessionId));
    }

    public Proposal draftForEdit(String id, String sessionId) {
        return database.read(c -> {
            var proposal = owned(c, id, sessionId);
            checkPendingVersion(c, proposal);
            return proposal;
        });
    }

    public Proposal preview(String sessionId, String replacesId, String planId, Kind kind, Long version,
                            Candidate candidate) {
        return database.transaction(c -> {
            var context = sessions.require(c, sessionId);
            var pending = proposals.findPendingForSession(c, sessionId);
            if (replacesId != null && (pending == null || !pending.id().equals(replacesId))) {
                throw ApiException.state("草稿状态已变化，请刷新后重试");
            }
            if (planId != null && requirePlan(c, planId).version() != version) throw ApiException.stale();
            Instant now = clock.instant();
            if (pending != null) {
                proposals.changeStatus(c, pending.id(), Status.SUPERSEDED, pending.planId(), now);
            }
            var proposal = new Proposal(UUID.randomUUID().toString(), sessionId, planId, kind, version,
                    candidate, Status.PENDING);
            proposals.create(c, proposal, now);
            sessions.save(c, sessionId, kind == Kind.CREATE ? candidate.constraints() : context.constraints(),
                    planId == null ? context.activePlanId() : planId, proposal.id());
            return proposal;
        });
    }

    public Proposal reject(String id, String sessionId) {
        return database.transaction(c -> {
            var proposal = owned(c, id, sessionId);
            if (proposal.status() == Status.REJECTED) return proposal;
            if (proposal.status() != Status.PENDING) throw ApiException.state("仅待确认提案可以拒绝");
            proposals.changeStatus(c, id, Status.REJECTED, proposal.planId(), clock.instant());
            return require(c, id);
        });
    }

    public Proposal forConfirmation(String id, String sessionId, Long requestedVersion) {
        return database.read(c -> {
            var proposal = owned(c, id, sessionId);
            if (proposal.status() == Status.APPLIED) return proposal;
            if (requestedVersion != null && !Objects.equals(requestedVersion, proposal.baseVersion())) {
                throw ApiException.stale();
            }
            checkPendingVersion(c, proposal);
            return proposal;
        });
    }

    public record Applied(Plan plan, boolean alreadyApplied) {}

    // 唯一调用入口是消耗本次授权的 CalendarTool。
    public Applied applyAuthorized(String id, String sessionId, Long baseVersion) {
        return database.transaction(c -> {
            var proposal = owned(c, id, sessionId);
            if (!Objects.equals(baseVersion, proposal.baseVersion())) throw ApiException.stale();
            if (proposal.status() == Status.APPLIED) return new Applied(requirePlan(c, proposal.planId()), true);
            Plan before = checkPendingVersion(c, proposal);
            var candidate = proposal.candidate();
            var goal = goals.validate(candidate.constraints());
            var warnings = validator.validate(candidate.tasks(), goal, proposal.kind(),
                    before == null ? List.of() : before.tasks(), LocalDate.now(clock));
            if (!candidate.warnings().containsAll(warnings)) throw ApiException.stale();

            Instant now = clock.instant();
            String planId = before == null ? UUID.randomUUID().toString() : before.id();
            if (before == null) {
                plans.save(c, planId, goal, now);
            } else if (!plans.updateIfVersion(c, planId, before.version(), goal, now)) {
                throw ApiException.stale();
            }
            applyTasks(c, planId, before, candidate.tasks(), now);
            if (!proposals.changeStatus(c, id, Status.APPLIED, planId, now)) {
                throw ApiException.state("提案已处理");
            }
            var context = sessions.require(c, sessionId);
            sessions.save(c, sessionId, context.constraints(), planId, id);
            return new Applied(requirePlan(c, planId), false);
        });
    }

    private void applyTasks(Connection c, String planId, Plan before, List<Task> candidate, Instant now)
            throws SQLException {
        Map<String, Task> previous = new HashMap<>();
        if (before != null) for (Task task : before.tasks()) previous.put(task.id(), task);
        for (Task task : candidate) {
            Task original = previous.remove(task.id());
            if (original == null) {
                tasks.insert(c, planId, task, now);
            } else if (!original.equals(task)) {
                tasks.update(c, planId, task, now);
            }
        }
        for (Task removed : previous.values()) tasks.deletePending(c, planId, removed.id());
    }

    private Proposal require(Connection c, String id) throws SQLException {
        var proposal = proposals.findById(c, id);
        if (proposal == null) throw ApiException.notFound("提案");
        return proposal;
    }

    private Proposal owned(Connection c, String id, String sessionId) throws SQLException {
        if (sessionId == null || sessionId.isBlank()) throw ApiException.invalid("sessionId 必填");
        var proposal = require(c, id);
        if (!proposal.sessionId().equals(sessionId)) throw ApiException.notFound("本会话内的提案");
        return proposal;
    }

    private Plan checkPendingVersion(Connection c, Proposal proposal) throws SQLException {
        if (proposal.status() != Status.PENDING) throw ApiException.state("提案已拒绝或已被替换");
        if (proposal.planId() == null) return null;
        Plan plan = requirePlan(c, proposal.planId());
        if (plan.version() != proposal.baseVersion()) throw ApiException.stale();
        return plan;
    }

    private Plan requirePlan(Connection c, String id) throws SQLException {
        Plan plan = plans.findById(c, id);
        if (plan == null) throw ApiException.notFound("计划");
        return plan;
    }
}
