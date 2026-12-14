package cn.neosong.study.tool;

import cn.neosong.study.domain.Proposal;
import cn.neosong.study.exception.ApiException;
import cn.neosong.study.service.ProposalService;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import java.time.Duration;
import org.springframework.stereotype.Component;

@Component
public class CalendarTool {
    private final ProposalService proposals;
    private final ThreadLocal<Grant> active = new ThreadLocal<>();
    private static final long TTL_NANOS = Duration.ofSeconds(60).toNanos();

    public CalendarTool(ProposalService proposals) {
        this.proposals = proposals;
    }

    public ProposalService.Applied withAuthorization(Proposal proposal, Runnable call) {
        if (active.get() != null) throw ApiException.state("已存在确认授权");
        Grant grant = new Grant(proposal, System.nanoTime() + TTL_NANOS);
        active.set(grant);
        RuntimeException modelFailure = null;
        try {
            try {
                call.run();
            } catch (RuntimeException failure) {
                modelFailure = failure;
            }
            if (grant.applied != null) return grant.applied;
            if (grant.failure != null) throw grant.failure;
            if (modelFailure != null) throw modelFailure;
            throw ApiException.modelError("模型未调用确认工具，提案仍可重试");
        } finally {
            active.remove();
        }
    }

    @Tool(name = "writeSchedule", value = "提交服务器已授权的提案。参数只能使用本次收到的提案 ID。")
    public String writeSchedule(@P("本次授权的提案 ID") String proposalId) {
        Grant grant = active.get();
        if (grant == null || grant.used) throw ApiException.state("缺少有效的单次确认授权");
        grant.used = true;
        try {
            if (System.nanoTime() - grant.expiry >= 0 || !grant.proposal.id().equals(proposalId)) {
                throw ApiException.state("确认授权已过期或提案 ID 不匹配");
            }
            grant.applied = proposals.applyAuthorized(proposalId, grant.proposal.sessionId(), grant.proposal.baseVersion());
            return "SQLite transaction committed";
        } catch (RuntimeException rejected) {
            grant.failure = rejected;
            return "Proposal was not applied";
        }
    }

    private static final class Grant {
        private final Proposal proposal;
        private final long expiry;
        private boolean used;
        private ProposalService.Applied applied;
        private RuntimeException failure;

        private Grant(Proposal proposal, long expiry) {
            this.proposal = proposal;
            this.expiry = expiry;
        }
    }
}
