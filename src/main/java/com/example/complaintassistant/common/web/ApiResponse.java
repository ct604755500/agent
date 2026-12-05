package com.example.complaintassistant.common.web;

import java.time.Instant;
import org.slf4j.MDC;

/**
 * 业务接口共用的 JSON 返回结构。
 *
 * @param code 业务结果码，成功时为 OK
 * @param message 面向调用方的结果说明
 * @param data 成功时返回的业务数据，失败时为空
 * @param traceId 用于关联本次请求的服务日志
 * @param timestamp 生成响应的 UTC 时间
 * @param <T> 业务数据类型
 */
public record ApiResponse<T>(
        String code, String message, T data, String traceId, Instant timestamp) {
    /** 将业务数据包装为成功响应。 */
    public static <T> ApiResponse<T> success(T data) {
        return new ApiResponse<>("OK", "成功", data, MDC.get("traceId"), Instant.now());
    }

    /** 根据业务错误码和提示生成错误响应。 */
    public static ApiResponse<Void> error(String code, String message) {
        return new ApiResponse<>(code, message, null, MDC.get("traceId"), Instant.now());
    }
}
