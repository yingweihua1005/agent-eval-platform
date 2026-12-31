package com.ai.aqp.controller;

import com.ai.aqp.exception.EvaluationException;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 将评测业务异常转换为工作台能直接展示的 HTTP 错误响应。
 *
 * <p>保留工作台读取的 message 字段，参数异常不回显原始输入。</p>
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    /**
     * 将评测业务异常转换为带 HTTP 状态码和错误消息的响应。
     *
     * <p>业务异常在事务退出后统一映射，避免异常处理干扰回滚。</p>
     *
     * @param error 本次操作抛出的异常
     * @return 带 HTTP 状态码和错误消息的响应
     */
    @ExceptionHandler(EvaluationException.class)
    public ResponseEntity<Map<String, String>> handle(EvaluationException error) {
        return ResponseEntity.status(error.getStatus()).body(Map.of("message", error.getMessage()));
    }

    /**
     * 错误响应只含稳定说明，防止参数值、凭据或数据库明细泄露。
     * @param error MVC 绑定异常、持久化异常或未预期的运行错误
     * @return 适合展示的状态与错误描述
     */
    @ExceptionHandler({org.springframework.web.bind.MethodArgumentNotValidException.class,
        org.springframework.web.bind.ServletRequestBindingException.class, RuntimeException.class})
    public ResponseEntity<Map<String,String>> failure(Exception error) {
        // 未知字段由反序列化层拒绝，错误信息只返回题号和固定能力名称。
        if (error instanceof org.springframework.http.converter.HttpMessageNotReadableException
                && error.getCause() instanceof com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException unknown) {
            int index=unknown.getPath().stream().mapToInt(com.fasterxml.jackson.databind.JsonMappingException.Reference::getIndex)
                    .filter(i->i>=0).findFirst().orElse(-1);
            if (index>=0) {
                String reason=switch (unknown.getPropertyName()) {
                    case "turns","messages","conversation" -> "不支持多轮脚本";
                    default -> unknown.getPath().stream().anyMatch(p->"limits".equals(p.getFieldName()))
                            ? "不支持该指标阈值" : "包含未支持的题目字段";
                };
                return ResponseEntity.badRequest().body(Map.of("message","第"+(index+1)+"题："+reason));
            }
        }
        if (error instanceof org.springframework.web.bind.MethodArgumentNotValidException invalid) {
            for (var field:invalid.getBindingResult().getFieldErrors()) {
                var path=java.util.regex.Pattern.compile("items\\[([0-9]+)\\]\\.spec\\.criteria\\.limits.*")
                        .matcher(field.getField());
                if (path.matches()) return ResponseEntity.badRequest().body(Map.of("message",
                        "第"+(Integer.parseInt(path.group(1))+1)+"题：指标阈值名称或范围不支持"));
            }
        }
        if(error instanceof org.springframework.dao.DuplicateKeyException ||
           error instanceof org.springframework.dao.EmptyResultDataAccessException)
            return ResponseEntity.status(409).body(Map.of("message","记录重复或版本已变更，请刷新后核对"));
        if(error instanceof org.springframework.web.bind.MethodArgumentNotValidException ||
           error instanceof org.springframework.web.bind.ServletRequestBindingException ||
           error instanceof org.springframework.http.converter.HttpMessageNotReadableException ||
           error instanceof org.springframework.beans.TypeMismatchException)
            return ResponseEntity.badRequest().body(Map.of("message","请核对必填字段、参数类型和长度"));
        String reference=java.util.UUID.randomUUID().toString();
        org.slf4j.LoggerFactory.getLogger(getClass()).error("请求异常 编号={} 类型={}",reference,error.getClass().getName());
        return ResponseEntity.status(error instanceof org.springframework.dao.DataAccessException?503:500)
                .body(Map.of("message","请求失败，请核对操作记录。错误编号 "+reference));
    }
}
