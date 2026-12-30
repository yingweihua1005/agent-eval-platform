package com.ai.aqp.observability;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 记录试次完成次数及执行耗时，为监控提供按结论分组的统计。
 *
 * <p>只用有限的结论类型分组，禁止把问题、账号或执行编号作为标签。</p>
 */
@Component
@RequiredArgsConstructor
public class EvaluationMetrics {

    private final MeterRegistry registry;

    /**
     * 统计已完成试次的结论与耗时。
     *
     * <p>写回成功后才记录一次。失联执行没有可信的耗时，跳过计时。</p>
     *
     * @param verdict 试次最终判定类别
     * @param elapsedMs 从提问到判分的耗时（毫秒），失联时为空
     */
    public void completed(String verdict, Long elapsedMs) {
        registry.counter("aqp.trials.completed", "verdict", verdict).increment();
        if (elapsedMs != null) {
            registry.timer("aqp.trials.duration", "verdict", verdict).record(elapsedMs, TimeUnit.MILLISECONDS);
        }
    }
}
