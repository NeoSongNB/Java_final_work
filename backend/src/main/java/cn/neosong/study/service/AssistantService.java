package cn.neosong.study.service;

import cn.neosong.study.ai.ModelClient;
import cn.neosong.study.domain.GoalConstraints;
import cn.neosong.study.domain.Proposal;
import cn.neosong.study.dto.Views.ChatReply;
import cn.neosong.study.dto.Views.PlanDetail;
import cn.neosong.study.dto.Views.ProposalView;
import cn.neosong.study.exception.ApiException;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class AssistantService {
    private static final Pattern EXAM_WEEKDAY = Pattern.compile(
            "(?:考试(?:在|是)?\\s*)?(?:下周|下星期|下礼拜|星期|礼拜|周)([一二三四五六日天])(?=\\s*(?:考|[，,。]|$))");
    private static final Pattern EXPLICIT_DATE = Pattern.compile("[0-9]{1,4}[-/年][0-9]{1,2}[-/月][0-9]{1,2}|[0-9]{1,2}月[0-9]{1,2}[日号]");
    private static final Map<String, String> FIELD_LABELS = Map.of("goal", "复习目标", "startDate", "开始日期",
            "examDate", "具体考试日期", "weekdayMinutes", "工作日可用时间", "weekendMinutes", "周末可用时间");

    private final SessionService sessions;
    private final ProposalService proposals;
    private final PlanService plans;
    private final ProgressService progress;
    private final ReplanService replans;
    private final GoalValidator goals;
    private final ModelClient model;
    private final Clock clock;
    private final Object[] chatLocks = java.util.stream.IntStream.range(0, 32).mapToObj(i -> new Object()).toArray();

    public AssistantService(SessionService sessions, ProposalService proposals, PlanService plans,
                            ProgressService progress, ReplanService replans, GoalValidator goals, ModelClient model,
                            Clock clock) {
        this.sessions = sessions;
        this.proposals = proposals;
        this.plans = plans;
        this.progress = progress;
        this.replans = replans;
        this.goals = goals;
        this.model = model;
        this.clock = clock;
    }

    public ChatReply chat(String sessionId, String message, String planId) {
        PlanService.requireText(message, "message");
        if (sessionId == null || sessionId.isBlank()) throw ApiException.invalid("sessionId 必填");
        synchronized (chatLocks[Math.floorMod(sessionId.hashCode(), chatLocks.length)]) {
            return route(sessionId, message.strip(), planId);
        }
    }

    private ChatReply route(String sessionId, String message, String planId) {
        var context = sessions.require(sessionId);
        if (planId != null && planId.isBlank()) throw ApiException.invalid("planId 无效");
        if (message.matches("(?is)^(?:确认|确认计划|确认方案|确认应用|confirm)(?:[。！! ]*)$")) {
            return ChatReply.message("请通过提案确认入口明确确认。");
        }
        var pending = proposals.pending(sessionId);
        String active = planId == null ? context.activePlanId() : planId;
        var targetGoal = active == null ? null : plans.get(active).constraints();
        LocalDate today = LocalDate.now(clock);
        LocalDate monday = today.with(TemporalAdjusters.next(DayOfWeek.MONDAY));
        var result = model.route(sessionId, new ModelClient.RouteInput(today, monday, monday.plusDays(6),
                context.constraints(), active, pending == null ? null : pending.id(), targetGoal, message));
        if (result == null || result.intent() == null) throw ApiException.modelError("模型未返回有效对话意图");
        try {
            return switch (result.intent()) {
                case COLLECT, GENERATE -> collect(sessionId, context.constraints(), context.examWindowStart(), active,
                        result, message, today, monday);
                case MODIFY -> modify(sessionId, pending, planId, active, message, result.needsClarification(), today);
                case REPLAN -> {
                    if (active == null || result.needsClarification()) yield askForPlan();
                    var patch = result.constraints();
                    var availability = patch == null || patch.weekdayMinutes() == null && patch.weekendMinutes() == null
                            ? null : new ReplanService.Availability(
                            or(patch.weekdayMinutes(), targetGoal.weekdayMinutes()),
                            or(patch.weekendMinutes(), targetGoal.weekendMinutes()));
                    yield proposal(replans.preview(active, sessionId, message, availability), today);
                }
                case QUERY -> {
                    if (active == null || result.needsClarification()) yield askForPlan();
                    if (result.query() == ModelClient.Query.PROGRESS) {
                        yield new ChatReply("PROGRESS", "当前计划进度", null, null, null, progress.get(active));
                    }
                    yield new ChatReply("PLAN", "当前计划", null, null, PlanDetail.of(plans.get(active), today), null);
                }
                case OTHER -> ChatReply.message("我可以帮你制定、修改 Java 复习计划，或查看进度并重排未完成任务。");
            };
        } catch (ApiException e) {
            if ("VALIDATION_FAILED".equals(e.code()) || "CLARIFICATION_NEEDED".equals(e.code())) {
                return ChatReply.question(e.getMessage(), null);
            }
            throw e;
        }
    }

    private ChatReply collect(String sessionId, GoalConstraints old, LocalDate storedExamWindow, String active,
                              ModelClient.Route route, String message, LocalDate today, LocalDate nextMonday) {
        var known = old == null ? new GoalConstraints(null, null, null, null, null, List.of()) : old;
        var patch = route.constraints() == null ? new ModelClient.ConstraintPatch(null, null, null, null, null, null)
                : route.constraints();
        LocalDate examWindow = nextWeek(message) ? nextMonday : storedExamWindow;
        LocalDate exam = resolveExam(patch.examDate(), message, examWindow, known.examDate());
        if (exam != null && exam.isBefore(today)) {
            throw ApiException.validation("考试日期已经过去，请提供新的考试日期", null);
        }
        Integer weekend = patch.weekendMinutes();
        if ((message.contains("工作日") || message.contains("周一到周五"))
                && !message.matches("(?s).*(周末|周六|周日|周天|双休|星期六|星期日|星期天).*")) {
            weekend = null;
        }
        LocalDate start = patch.startDate() == null ? or(known.startDate(), today)
                : PlanService.parseModelDate(patch.startDate());
        var merged = new GoalConstraints(or(patch.goal(), known.goal()), start, exam,
                or(patch.weekdayMinutes(), known.weekdayMinutes()), or(weekend, known.weekendMinutes()),
                or(patch.preferences(), known.preferences()));
        var missing = goals.missingFields(merged);
        if (merged.weekdayMinutes() != null && (merged.weekdayMinutes() < 0 || merged.weekdayMinutes() > 1440)
                || merged.weekendMinutes() != null && (merged.weekendMinutes() < 0 || merged.weekendMinutes() > 1440)) {
            throw ApiException.validation("请补充合法的每日可用分钟数", null);
        }
        if (exam != null && (!start.isBefore(exam) || exam.isAfter(start.plusYears(1)))) {
            throw ApiException.validation("请确认开始日期早于考试日期，且复习期限最多一年", null);
        }
        if (missing.isEmpty()) goals.validate(merged);
        sessions.rememberConstraints(sessionId, merged, active, examWindow);
        if (!missing.isEmpty()) {
            return ChatReply.question("请补充" + String.join("、", missing.stream().map(FIELD_LABELS::get).toList()) + "。",
                    missing);
        }
        if (route.needsClarification()) return ChatReply.question("请补充需要安排的复习范围或时间。", null);
        return proposal(plans.generate(sessionId, merged, message), today);
    }

    private ChatReply modify(String sessionId, Proposal pending, String explicitPlan, String active, String message,
                             boolean clarification, LocalDate today) {
        if (clarification) return ChatReply.question("请说明要调整的任务和目标日期或其他改动。", null);
        if (explicitPlan == null && pending != null) {
            return proposal(modifyDraft(sessionId, pending.id(), message), today);
        }
        if (active == null) return askForPlan();
        return proposal(plans.modifyPlan(sessionId, active, message), today);
    }

    public Proposal modifyDraft(String sessionId, String proposalId, String instruction) {
        PlanService.requireText(instruction, "instruction");
        var draft = proposals.draftForEdit(proposalId, sessionId);
        if (draft.kind() == Proposal.Kind.REPLAN) return replans.modifyDraft(draft, instruction);
        return plans.modifyDraft(sessionId, proposalId, instruction);
    }

    private LocalDate resolveExam(String date, String message, LocalDate examWindow, LocalDate known) {
        boolean next = nextWeek(message);
        var weekday = EXAM_WEEKDAY.matcher(message);
        boolean hasWeekday = weekday.find() && !message.contains("周一到周五");
        if (examWindow != null && hasWeekday && (next || known == null)
                && !EXPLICIT_DATE.matcher(message).find()) {
            int offset = "一二三四五六日天".indexOf(weekday.group(1));
            return examWindow.plusDays(Math.min(6, offset));
        }
        if (next && !EXPLICIT_DATE.matcher(message).find() && !hasWeekday) return null;
        return date == null ? known : PlanService.parseModelDate(date);
    }

    private static boolean nextWeek(String message) {
        return message.contains("下周") || message.contains("下星期") || message.contains("下礼拜");
    }

    private ChatReply askForPlan() {
        return ChatReply.question("请指定要查看、修改或重排的已确认计划。", List.of("planId"));
    }

    private ChatReply proposal(Proposal proposal, LocalDate today) {
        return ChatReply.proposal(ProposalView.of(proposal, today));
    }

    private static <T> T or(T value, T fallback) {
        return value == null ? fallback : value;
    }
}
