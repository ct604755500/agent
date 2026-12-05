package com.example.complaintassistant.common.error;

/** 稳定的机器可读错误码；外部响应不包含模型上游错误原文或数据库信息。 */
public enum ErrorCode {
    INVALID_REQUEST,
    MODEL_TIMEOUT,
    MODEL_UNAVAILABLE,
    INVALID_MODEL_OUTPUT,
    SESSION_NOT_FOUND,
    SESSION_MODIFIED,
    COMPLAINT_NOT_FOUND,
    REMINDER_NOT_ALLOWED,
    REMINDER_DRAFT_NOT_FOUND,
    REMINDER_ALREADY_DECIDED,
    INFRASTRUCTURE_UNAVAILABLE,
    INTERNAL_ERROR
}
