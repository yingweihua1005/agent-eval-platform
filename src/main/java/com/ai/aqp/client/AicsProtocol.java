package com.ai.aqp.client;

import java.util.Map;

/** 客服 HTTP 协议的受理判定，响应头和业务码必须同时符合契约。 */
final class AicsProtocol {
    /** 错误码映射按 HTTP 状态固定，矛盾响应不能证明未派发。 */
    private static final Map<String,Integer> STATUS=Map.of(
            "AICS-1001",400,"AICS-1002",401,"AICS-1003",403,"AICS-1004",404,
            "AICS-2001",429,"AICS-2005",429,"AICS-2003",503,"AICS-2004",503,
            "AICS-2101",409,"AICS-2102",409);

    /** 首次提交和后续只读操作分别解释错误。 */
    enum Decision { OK, ACCEPTED, NOT_ACCEPTED, RECONCILE, RELOGIN, REVOKED, EXPIRED, RETRY, CONFIG_DRIFT, CONFLICT, INVALID }

    /** 工具类禁止实例化。 */
    private AicsProtocol() {}

    /**
     * 先判定受理证据，再区分只读身份和临时错误。
     * @param status HTTP 状态码
     * @param code 客服业务码
     * @param acceptance 受理响应头，可缺失
     * @param submitted 是否为首次提交响应
     * @return 请求的唯一处置方式
     */
    static Decision decide(int status,String code,String acceptance,boolean submitted) {
        boolean success="AICS-0000".equals(code);
        boolean known=code!=null && STATUS.getOrDefault(code,0)==status;
        if (status==410 && "AICS-2103".equals(code)) return Decision.EXPIRED;
        if (submitted) {
            if ("ACCEPTED".equals(acceptance))
                return status==200 && success || status==503 && known ? Decision.ACCEPTED : Decision.RECONCILE;
            if (known && "AICS-2102".equals(code)) return Decision.CONFLICT;
            if (!known || !"NOT_ACCEPTED".equals(acceptance)) return Decision.RECONCILE;
            return "AICS-2101".equals(code)?Decision.CONFIG_DRIFT:Decision.NOT_ACCEPTED;
        }
        if (status==200 && success) return Decision.OK;
        if (status==202 && success) return Decision.RETRY;
        if (!known) return Decision.INVALID;
        return switch(status) {
            case 401 -> Decision.RELOGIN;
            case 403 -> Decision.REVOKED;
            case 404,429,503 -> Decision.RETRY;
            default -> Decision.INVALID;
        };
    }
}
