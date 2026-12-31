package com.ai.aqp.security;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 普通目标管理保留，未开放的实际写入和诊断入口关闭。 */
class AicsAccessTest {
    /** 工作台直达地址和页面入口应统一拒绝。 */
    @Test
    void restrictActions() {
        assertFalse(LocalAccessFilter.customerRoute("/aqp/v1/duels/plan",false));
        assertFalse(LocalAccessFilter.customerRoute("/aqp/v1/duels/diagnostic",true));
        assertFalse(LocalAccessFilter.customerRoute("/aqp/v1/quality/import",false));
        assertTrue(LocalAccessFilter.customerRoute("/aqp/v1/duels/targets/id/probe",true));
        assertTrue(LocalAccessFilter.customerRoute("/aqp/v1/duels",true));
        assertTrue(LocalAccessFilter.customerRoute("/aqp/v1/runs/plan",false));
    }
}
