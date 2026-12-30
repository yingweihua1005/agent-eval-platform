package com.ai.aqp.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 封装评测操作失败的 HTTP 状态与可向操作者展示的原因。
 *
 * <p>工作台可直接展示的业务错误，不拼接 SQL、账号或下游响应。</p>
 */
@Getter
public class EvaluationException extends RuntimeException {

    private final HttpStatus status;

    /**
     * 为可展示的评测错误绑定 HTTP 响应状态。
     *
     * <p>由工厂方法统一绑定响应状态和可展示的业务错误。</p>
     *
     * @param status 对外返回的 HTTP 状态
     * @param message 提供给调用方的错误说明
     */
    private EvaluationException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    /**
     * 创建请求参数无效异常。
     *
     * <p>请求结构合法，业务约束未通过。</p>
     *
     * @param message 提供给调用方的错误说明
     * @return 请求参数无效异常
     */
    public static EvaluationException invalid(String message) {
        return new EvaluationException(HttpStatus.UNPROCESSABLE_ENTITY, message);
    }

    /**
     * 创建业务状态冲突异常。
     *
     * <p>计划、修订或幂等键冲突，需重新核对。</p>
     *
     * @param message 提供给调用方的错误说明
     * @return 业务状态冲突异常
     */
    public static EvaluationException conflict(String message) {
        return new EvaluationException(HttpStatus.CONFLICT, message);
    }

    /**
     * 创建目标记录不存在异常。
     *
     * <p>请求的修订、题集、批次或执行不存在。</p>
     *
     * @return 目标记录不存在异常
     */
    public static EvaluationException missing() {
        return new EvaluationException(HttpStatus.NOT_FOUND, "未找到对应记录");
    }
}
