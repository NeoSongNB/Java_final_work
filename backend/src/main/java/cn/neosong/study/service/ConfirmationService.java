package cn.neosong.study.service;

import cn.neosong.study.ai.ModelClient;
import cn.neosong.study.domain.Proposal.Status;
import cn.neosong.study.dto.Views.PlanDetail;
import cn.neosong.study.exception.ApiException;
import cn.neosong.study.infrastructure.CalendarFileService;
import cn.neosong.study.infrastructure.OperationLogService;
import cn.neosong.study.tool.CalendarTool;
import java.time.Clock;
import java.time.LocalDate;
import org.springframework.stereotype.Service;

import static cn.neosong.study.infrastructure.OperationLogService.Operation.PLAN_CONFIRM;

@Service
public class ConfirmationService {
    public record Result(String proposalId, Status status, boolean alreadyApplied, PlanDetail plan,
                         boolean scheduleSynced, String message) {}

    private final ProposalService proposals;
    private final PlanService plans;
    private final CalendarTool tool;
    private final ModelClient model;
    private final CalendarFileService calendar;
    private final OperationLogService log;
    private final Clock clock;

    public ConfirmationService(ProposalService proposals, PlanService plans, CalendarTool tool, ModelClient model,
                               CalendarFileService calendar, OperationLogService log, Clock clock) {
        this.proposals = proposals;
        this.plans = plans;
        this.tool = tool;
        this.model = model;
        this.calendar = calendar;
        this.log = log;
        this.clock = clock;
    }

    public Result confirm(String id, String sessionId, Boolean confirmed, Long baseVersion) {
        ProposalService.Applied applied;
        try {
            if (!Boolean.TRUE.equals(confirmed)) throw ApiException.invalid("确认请求必须明确提交 confirmed: true");
            var proposal = proposals.forConfirmation(id, sessionId, baseVersion);
            applied = proposal.status() == Status.APPLIED
                    ? new ProposalService.Applied(plans.get(proposal.planId()), true)
                    : tool.withAuthorization(proposal, () -> model.confirm(id, tool));
        } catch (RuntimeException failure) {
            log.append(PLAN_CONFIRM, "FAILED", id, failure instanceof ApiException e ? e.code() : "INTERNAL_ERROR");
            throw failure;
        }
        boolean synced = calendar.syncFromDatabase().synced();
        log.append(PLAN_CONFIRM, synced ? "SUCCESS" : "PARTIAL", id, synced ? null : "SCHEDULE_WRITE_FAILED");
        return new Result(id, Status.APPLIED, applied.alreadyApplied(),
                PlanDetail.of(applied.plan(), LocalDate.now(clock)), synced,
                synced ? "计划已确认，日程已同步" : "计划已确认、日程同步失败");
    }
}
