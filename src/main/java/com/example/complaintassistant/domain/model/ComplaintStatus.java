package com.example.complaintassistant.domain.model;

import java.time.OffsetDateTime;

/** 一次查询从业务工单快照取得的事实。 */
public record ComplaintStatus(
        String complaintId, String status, String department, OffsetDateTime lastUpdateTime) {}
