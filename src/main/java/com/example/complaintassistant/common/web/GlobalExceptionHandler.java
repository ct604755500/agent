package com.example.complaintassistant.common.web;

import com.example.complaintassistant.common.error.ApplicationException;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.util.DisconnectedClientHelper;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 把业务错误码转成 HTTP 状态，例如会话并发写入冲突返回 409。 */
    @ExceptionHandler(ApplicationException.class)
    public ResponseEntity<ApiResponse<Void>> application(ApplicationException error) {
        HttpStatus status =
                switch (error.code()) {
                    case INVALID_REQUEST -> HttpStatus.BAD_REQUEST;
                    case SESSION_NOT_FOUND, COMPLAINT_NOT_FOUND, REMINDER_DRAFT_NOT_FOUND ->
                            HttpStatus.NOT_FOUND;
                    case SESSION_MODIFIED, REMINDER_NOT_ALLOWED, REMINDER_ALREADY_DECIDED ->
                            HttpStatus.CONFLICT;
                    case MODEL_TIMEOUT -> HttpStatus.GATEWAY_TIMEOUT;
                    case MODEL_UNAVAILABLE, INVALID_MODEL_OUTPUT -> HttpStatus.BAD_GATEWAY;
                    case INFRASTRUCTURE_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
                    default -> HttpStatus.INTERNAL_SERVER_ERROR;
                };
        return ResponseEntity.status(status)
                .body(ApiResponse.error(error.code().name(), error.getMessage()));
    }

    /** 请求体、路径或请求头校验失败时，统一返回 400。 */
    @ExceptionHandler({
        MethodArgumentNotValidException.class,
        HttpMessageNotReadableException.class,
        MethodArgumentTypeMismatchException.class,
        ConstraintViolationException.class,
        HandlerMethodValidationException.class,
        MissingRequestHeaderException.class
    })
    public ResponseEntity<ApiResponse<Void>> invalid(Exception error) {
        return ResponseEntity.badRequest()
                .contentType(MediaType.APPLICATION_JSON)
                .body(ApiResponse.error("INVALID_REQUEST", "请求参数格式不正确，请检查请求体、用户身份或资源标识"));
    }

    @ExceptionHandler({
        DataAccessException.class,
        org.springframework.transaction.TransactionException.class
    })
    public ResponseEntity<ApiResponse<Void>> infrastructure(RuntimeException error) {
        // 日志只记异常类型，避免上游错误详情带出用户输入、连接地址或凭据。
        log.error("Infrastructure operation failed: type={}", error.getClass().getSimpleName());
        return ResponseEntity.status(503)
                .body(ApiResponse.error("INFRASTRUCTURE_UNAVAILABLE", "存储服务暂不可用，请稍后重试"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> unexpected(
            Exception error, HttpServletResponse response) {
        // 流式响应断开时，客户端已无法接收错误体。
        if (DisconnectedClientHelper.isClientDisconnectedException(error)) return null;
        if (response.isCommitted()) {
            log.debug("Response closed: type={}", error.getClass().getSimpleName());
            return null;
        }
        // 例如请求用错了 HTTP 方法，保留 Spring 给出的 405，前端才能按实际原因处理。
        if (error instanceof ErrorResponse framework)
            return ResponseEntity.status(framework.getStatusCode())
                    .headers(framework.getHeaders())
                    .body(ApiResponse.error("INVALID_REQUEST", "请求路径、方法或媒体类型不受支持"));
        log.error("Unexpected request failure: type={}", error.getClass().getSimpleName());
        return ResponseEntity.internalServerError()
                .body(ApiResponse.error("INTERNAL_ERROR", "服务内部错误，请通过 traceId 联系维护人员"));
    }
}
