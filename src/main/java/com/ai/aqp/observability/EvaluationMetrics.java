package com.ai.aqp.observability;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 只用有限的结论类型分组，禁止把问题、账号或执行编号作为标签。 */
@Component
@RequiredArgsConstructor
public class EvaluationMetrics {

    private final MeterRegistry registry;

    /** 写回成功后才记录一次。失联执行没有可信的耗时，跳过计时。 */
    public void completed(String verdict, Long elapsedMs) {
        registry.counter("aqp.trials.completed", "verdict", verdict).increment();
        if (elapsedMs != null) {
            registry.timer("aqp.trials.duration", "verdict", verdict).record(elapsedMs, TimeUnit.MILLISECONDS);
        }
    }
}
