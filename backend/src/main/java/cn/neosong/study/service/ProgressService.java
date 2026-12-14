package cn.neosong.study.service;

import cn.neosong.study.dto.Views.Progress;
import java.time.Clock;
import java.time.LocalDate;
import org.springframework.stereotype.Service;

@Service
public class ProgressService {
    private final PlanService plans;
    private final Clock clock;

    public ProgressService(PlanService plans, Clock clock) {
        this.plans = plans;
        this.clock = clock;
    }

    public Progress get(String planId) {
        return Progress.of(plans.get(planId).tasks(), LocalDate.now(clock));
    }
}
