package com.ai.aqp.runner;

/** 失租时只恢复已确认阶段。数据库原预算与核账窗口分开判断。 */
final class AicsRecovery {
    /** 无共享进程状态。 */
    private AicsRecovery() {}

    /**
     * 只有未派发的尝试可以恢复首次发题权。
     * @param stage 已持久化阶段
     * @param budgetRemaining 原执行窗口是否仍有效
     * @return 本次接管允许的操作
     */
    static String takeover(String stage,boolean budgetRemaining) {
        if ("CLAIMED".equals(stage) && !budgetRemaining) return "EXPIRED";
        return "AGENT".equals(stage)?"LOOKUP":stage;
    }
}
