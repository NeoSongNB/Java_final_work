package cn.neosong.study.service;

import cn.neosong.study.ai.ModelClient;
import cn.neosong.study.domain.GoalConstraints;
import cn.neosong.study.domain.Plan;
import cn.neosong.study.domain.Proposal;
import cn.neosong.study.domain.Proposal.Candidate;
import cn.neosong.study.domain.Proposal.Kind;
import cn.neosong.study.domain.Task;
import cn.neosong.study.exception.ApiException;
import cn.neosong.study.infrastructure.Database;
import cn.neosong.study.infrastructure.OperationLogService;
import cn.neosong.study.repository.PlanRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

import static cn.neosong.study.infrastructure.OperationLogService.Operation.PLAN_GENERATE;
import static cn.neosong.study.infrastructure.OperationLogService.Operation.PLAN_MODIFY;

@Service
public class PlanService {
    private final Database database;
    private final PlanRepository plans;
    private final ProposalService proposals;
    private final SessionService sessions;
    private final GoalValidator goals;
    private final PlanValidator validator;
    private final ModelClient model;
    private final OperationLogService log;
    private final Clock clock;

    public PlanService(Database database, PlanRepository plans, ProposalService proposals, SessionService sessions,
                       GoalValidator goals, PlanValidator validator, ModelClient model, OperationLogService log,
                       Clock clock) {
        this.database = database;
        this.plans = plans;
        this.proposals = proposals;
        this.sessions = sessions;
        this.goals = goals;
        this.validator = validator;
        this.model = model;
        this.log = log;
        this.clock = clock;
    }

    public Plan get(String id) {
        return database.read(c -> {
            Plan plan = plans.findById(c, id);
            if (plan == null) throw ApiException.notFound("计划");
            return plan;
        });
    }

    public List<Plan> list() {
        return database.read(plans::list);
    }

    public Proposal generate(String sessionId, GoalConstraints constraints) {
        return generate(sessionId, constraints, null);
    }

    Proposal generate(String sessionId, GoalConstraints constraints, String instruction) {
        return log.record(PLAN_GENERATE, sessionId, () -> {
            sessions.require(sessionId);
            var goal = goals.validate(constraints);
            if (goal.startDate().datesUntil(goal.examDate()).noneMatch(day -> goal.minutesOn(day) > 0)) {
                throw ApiException.validation("考试前没有可用日期，请调整可用时间", null);
            }
            var output = model.generate(new ModelClient.PlanningInput(LocalDate.now(clock), goal, List.of(),
                    instruction, "分配复习和练习任务"));
            List<Task> candidate = materialize(output, List.of());
            var warnings = validator.validate(candidate, goal, Kind.CREATE, List.of(), LocalDate.now(clock));
            return proposals.preview(sessionId, null, null, Kind.CREATE, null,
                    new Candidate(goal, candidate, List.of(), "待确认复习计划", warnings));
        });
    }

    public Proposal modifyDraft(String sessionId, String proposalId, String instruction) {
        return log.record(PLAN_MODIFY, proposalId, () -> {
            Proposal draft = proposals.draftForEdit(proposalId, sessionId);
            if (draft.kind() == Kind.REPLAN) {
                throw ApiException.state("请通过重排预览继续修改重排方案");
            }
            List<Task> original = draft.planId() == null ? List.of() : get(draft.planId()).tasks();
            return modify(sessionId, proposalId, draft.planId(), draft.baseVersion(), draft.kind(),
                    draft.candidate().constraints(), draft.candidate().tasks(), original, instruction);
        });
    }

    public Proposal modifyPlan(String sessionId, String planId, String instruction) {
        return log.record(PLAN_MODIFY, planId, () -> {
            sessions.require(sessionId);
            Plan plan = get(planId);
            return modify(sessionId, null, planId, plan.version(), Kind.UPDATE, plan.constraints(),
                    plan.tasks(), plan.tasks(), instruction);
        });
    }

    private Proposal modify(String sessionId, String replacesId, String planId, Long baseVersion, Kind kind,
                            GoalConstraints goal, List<Task> shown, List<Task> original, String instruction) {
        requireText(instruction, "instruction");
        var output = model.modify(new ModelClient.PlanningInput(LocalDate.now(clock), goal, shown, instruction,
                "只实施用户明确要求的修改"));
        List<Task> candidate = materialize(output, shown);
        GoalConstraints revisedGoal = modifyConstraints(goal, output.constraints());
        var warnings = validator.validate(candidate, revisedGoal, kind, original, LocalDate.now(clock));
        return proposals.preview(sessionId, replacesId, planId, kind, baseVersion,
                new Candidate(revisedGoal, candidate, kind == Kind.UPDATE ? original : shown, "待确认的计划修改", warnings));
    }

    private List<Task> materialize(ModelClient.PlanOutput output, List<Task> current) {
        if (output == null || output.tasks() == null && !output.needsClarification()) {
            throw ApiException.modelError("模型缺少候选任务");
        }
        if (output.needsClarification()) {
            throw ApiException.clarification("无法得到明确可行的方案，请补充具体任务、日期或可用时间");
        }
        Map<String, Task> existing = new HashMap<>();
        for (Task task : current) existing.put(task.id(), task);
        Set<String> omitted = new HashSet<>(existing.keySet());
        List<Task> result = new ArrayList<>();
        for (ModelClient.TaskIdea item : output.tasks()) {
            if (item == null) throw ApiException.validation("候选任务不能为空", null);
            String id = item.id();
            Task old = null;
            if (!current.isEmpty() && id != null && !id.isBlank()) {
                old = existing.get(id);
                if (old == null) throw ApiException.validation("候选任务使用了未知 ID", null);
                omitted.remove(id);
            }
            LocalDate date = parseModelDate(item.date());
            String title = item.title() == null ? null : item.title().strip();
            result.add(new Task(old == null ? UUID.randomUUID().toString() : old.id(), title, date,
                    item.estimatedMinutes(), item.sourceRef(), old == null ? Task.Status.PENDING : old.status(),
                    old == null ? null : old.completedAt()));
        }
        Set<String> declared = output.removedTaskIds() == null ? Set.of() : new HashSet<>(output.removedTaskIds());
        if (!omitted.equals(declared) || declared.stream().anyMatch(id -> existing.get(id).status() == Task.Status.COMPLETED)) {
            throw ApiException.validation("候选方案遗漏原任务 ID，或尝试删除已完成任务", null);
        }
        return result.stream().sorted(Comparator.comparing(Task::date).thenComparing(Task::id)).toList();
    }

    private GoalConstraints modifyConstraints(GoalConstraints old, ModelClient.ConstraintPatch patch) {
        if (patch == null) return old;
        return goals.validate(new GoalConstraints(or(patch.goal(), old.goal()),
                patch.startDate() == null ? old.startDate() : parseModelDate(patch.startDate()),
                patch.examDate() == null ? old.examDate() : parseModelDate(patch.examDate()),
                or(patch.weekdayMinutes(), old.weekdayMinutes()), or(patch.weekendMinutes(), old.weekendMinutes()),
                or(patch.preferences(), old.preferences())));
    }

    private static <T> T or(T value, T fallback) {
        return value == null ? fallback : value;
    }

    static LocalDate parseModelDate(String date) {
        try {
            if (date != null && date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) return LocalDate.parse(date);
        } catch (DateTimeParseException ignored) {
            // 返回稳定的客户端错误，避免泄露模型原始输出。
        }
        throw ApiException.validation("候选日期须为有效的 YYYY-MM-DD", null);
    }

    static void requireText(String text, String name) {
        if (text == null || text.isBlank() || text.length() > 4000) {
            throw ApiException.invalid(name + " 需为 1–4000 字符");
        }
    }
}
