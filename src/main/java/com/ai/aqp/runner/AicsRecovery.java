package com.ai.aqp.runner;

/** 失租时只恢复已确认阶段。数据库原预算与核账窗口分开判断。 */
final class AicsRecovery {
    /** 无共享进程状态。 */
    private AicsRecovery() {}

    /**
     * 已存原答和未提交问答使用原预算。LOOKUP 的单次只读窗口另算。
     * @param stage 接管后阶段
     * @return 是否保留原截止
     */
    static boolean keepExecutionDeadline(String stage) {
        return "CLAIMED".equals(stage) || "ANSWERED".equals(stage);
    }

    /**
     * 已核账的客服任务可能没有展示轨迹，仍须另行验签原始 RUN 与绑定。
     * @param customer 是否为冻结的客服协议
     * @param summary 历史展示结论
     * @param saved 是否有有效期内的首判原件
     * @return 是否允许进入原件核验
     */
    static boolean hasSource(boolean customer,com.ai.aqp.dto.TrialResult summary,boolean saved) {
        if (summary==null) return false;
        return customer?saved:summary.trace()!=null && summary.answer()!=null;
    }

    /**
     * 只有未派发的尝试可以恢复首次发题权。
     * @param stage 已持久化阶段
     * @param budgetRemaining 原执行窗口是否仍有效
     * @return 本次接管允许的操作
     */
    static String takeover(String stage,boolean budgetRemaining) {
        if ("ANSWERED".equals(stage) && !budgetRemaining) return "ANSWERED_EXPIRED";
        if ("CLAIMED".equals(stage) && !budgetRemaining) return "EXPIRED";
        return "AGENT".equals(stage)?"LOOKUP":stage;
    }
}
