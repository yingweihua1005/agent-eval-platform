package com.ai.aqp.codec;

import static com.ai.aqp.codec.PlanCodec.decode;
import static com.ai.aqp.codec.PlanCodec.digest;
import static com.ai.aqp.codec.PlanCodec.encode;
import static com.ai.aqp.grader.AnswerTextGrader.VERSION;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.ai.aqp.dto.CaseItem;
import com.ai.aqp.dto.CaseSpec;
import com.ai.aqp.dto.RunPlan;
import com.ai.aqp.dto.RunRequest;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 检查历史计划序列化后的摘要兼容性。
 *
 * <p>使用重构前的 JSON 样本固定摘要，避免字段顺序或空值策略改变旧计划。</p>
 */
class PlanCodecTest {

    /** 变更计划中的有效输入必须导致确认摘要改变。 */
    @Test
    void fullInputsBindDigest() {
        var spec = new CaseSpec("查订单", List.of("订单"), List.of("撤销"));
        var items = List.of(new CaseItem(null, 0, spec));
        var first = new RunRequest(items, 1, null, List.of(), null);
        var plan = new RunPlan("build-00123", 8080, VERSION, first);
        // 历史样本使用当时的文本判分版本。现行版本单独进行往返与输入变更验证。
        var legacy = new RunPlan("build-00123", 8080, "answer-text-v1", first);
        assertEquals("233e033d19e3bc67976b3f3219e56e319d1b0b55470ccae556e344cb815826b1", digest(legacy));
        assertEquals(digest(plan), digest(decode(encode(plan), RunPlan.class)));
        assertNotEquals(digest(plan), digest(new RunPlan("build-10123", 8080, VERSION, first)));
        var twice = new RunRequest(items, 2, null, List.of(), null);
        assertNotEquals(digest(plan), digest(new RunPlan(plan.build(), 8080, VERSION, twice)));
        assertNotEquals(digest(plan), digest(new RunPlan(plan.build(), 8081, VERSION, first)));
    }
}
