package com.ai.aqp.runner;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** 取回原件与恢复外调权分离，已派发的任务不重复执行。 */
class AicsRecoveryTest {
    /** 取回 ANSWERED 后剩余 95 秒不被 30 秒核账时钟截断。 */
    @Test
    void preserveAnsweredBudget() {
        assertEquals(true,AicsRecovery.keepExecutionDeadline("ANSWERED"));
        assertEquals(true,AicsRecovery.keepExecutionDeadline("CLAIMED"));
        assertEquals(false,AicsRecovery.keepExecutionDeadline("LOOKUP"));
        assertEquals(false,AicsRecovery.keepExecutionDeadline("JUDGING"));
    }

    /** 处理 JUDGE_UNKNOWN 后允许凭原答重判，不能依赖脱敏摘要包含执行轨迹。 */
    @Test
    void recoverCheckedJudge() {
        var withoutTrace=com.ai.aqp.dto.TrialResult.error("裁判结果待核对",null);
        assertEquals(true,AicsRecovery.hasSource(true,withoutTrace,true));
        assertEquals(false,AicsRecovery.hasSource(true,withoutTrace,false));
        assertEquals(false,AicsRecovery.hasSource(false,withoutTrace,true));
        assertEquals(false,AicsRecovery.hasSource(true,null,true));
    }

    /** 原预算仅影响未派发的尝试。核账丢失不可重新开启。 */
    @Test
    void takeover() {
        assertEquals("CLAIMED",AicsRecovery.takeover("CLAIMED",true));
        assertEquals("EXPIRED",AicsRecovery.takeover("CLAIMED",false));
        assertEquals("ANSWERED",AicsRecovery.takeover("ANSWERED",true));
        assertEquals("ANSWERED_EXPIRED",AicsRecovery.takeover("ANSWERED",false));
        assertEquals("LOOKUP",AicsRecovery.takeover("AGENT",false));
        assertEquals("RECONCILING",AicsRecovery.takeover("RECONCILING",true));
        assertEquals("SCORED",AicsRecovery.takeover("SCORED",false));
        assertEquals("JUDGING",AicsRecovery.takeover("JUDGING",true));
    }
}
