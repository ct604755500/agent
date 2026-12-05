package com.example.complaintassistant.domain.model;

/** 由检索服务返回的可定位规范条款。 */
public record PolicyCitation(
        String documentId, String title, String version, String section, String excerpt) {}
