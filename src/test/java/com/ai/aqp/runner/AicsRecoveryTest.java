package com.ai.aqp.runner;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** 取回原件与恢复外调权分离，已派发的任务不重复执行。 */
class AicsRecoveryTest {
    /** 原预算仅影响未派发的尝试。核账丢失不可重新开启。 */
    @Test
    void takeover() {
        assertEquals("CLAIMED",AicsRecovery.takeover("CLAIMED",true));
        assertEquals("EXPIRED",AicsRecovery.takeover("CLAIMED",false));
        assertEquals("LOOKUP",AicsRecovery.takeover("AGENT",false));
        assertEquals("RECONCILING",AicsRecovery.takeover("RECONCILING",true));
        assertEquals("SCORED",AicsRecovery.takeover("SCORED",false));
        assertEquals("JUDGING",AicsRecovery.takeover("JUDGING",true));
    }
}
