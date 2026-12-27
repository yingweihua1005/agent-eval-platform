package com.ai.aqp.controller;

import com.ai.aqp.exception.EvaluationException;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 保留工作台读取的 message 字段，参数绑定错误由 Spring MVC 按 400 处理。 */
@RestControllerAdvice
public class ApiExceptionHandler {

    /** 业务异常在事务退出后统一映射，避免异常处理干扰回滚。 */
    @ExceptionHandler(EvaluationException.class)
    public ResponseEntity<Map<String, String>> handle(EvaluationException error) {
        return ResponseEntity.status(error.getStatus()).body(Map.of("message", error.getMessage()));
    }
}
