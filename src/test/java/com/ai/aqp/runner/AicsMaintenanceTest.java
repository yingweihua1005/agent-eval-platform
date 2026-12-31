package com.ai.aqp.runner;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 不能因本机不匹配而取消仍有合格副本的任务。 */
class AicsMaintenanceTest {
    /** 暂停和预算的等待时钟与部署漂移分开。 */
    @Test
    void onlyDriftExpires() {
        assertFalse(AicsMaintenance.expired("WAITING_TARGET",null,7200));
        assertFalse(AicsMaintenance.expired("PAUSED","PAUSED",7200));
        assertFalse(AicsMaintenance.expired("DAILY_BUDGET","DAILY_BUDGET",7200));
        assertFalse(AicsMaintenance.expired(null,"VERSION_DRIFT",7200));
        assertTrue(AicsMaintenance.expired("VERSION_DRIFT","VERSION_DRIFT",1800));
        assertFalse(AicsMaintenance.expired("VERSION_DRIFT","VERSION_DRIFT",1799));
    }
}
