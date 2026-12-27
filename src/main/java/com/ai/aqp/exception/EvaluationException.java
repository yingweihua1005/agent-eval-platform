package com.ai.aqp.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/** 工作台可直接展示的业务错误，不拼接 SQL、账号或下游响应。 */
@Getter
public class EvaluationException extends RuntimeException {

    private final HttpStatus status;

    /** 由工厂方法统一绑定响应状态和可展示的业务错误。 */
    private EvaluationException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    /** 请求结构合法，业务约束未通过。 */
    public static EvaluationException invalid(String message) {
        return new EvaluationException(HttpStatus.UNPROCESSABLE_ENTITY, message);
    }

    /** 计划、修订或幂等键冲突，需重新核对。 */
    public static EvaluationException conflict(String message) {
        return new EvaluationException(HttpStatus.CONFLICT, message);
    }

    /** 请求的修订、题集、批次或执行不存在。 */
    public static EvaluationException missing() {
        return new EvaluationException(HttpStatus.NOT_FOUND, "未找到对应记录");
    }
}
