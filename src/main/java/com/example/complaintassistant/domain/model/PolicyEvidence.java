package com.example.complaintassistant.domain.model;

import java.util.List;

/** 本轮规范检索结果及真实命中的条款。 */
public record PolicyEvidence(Status status, List<PolicyCitation> citations) {
    public PolicyEvidence {
        citations = List.copyOf(citations);
    }

    public static PolicyEvidence empty(Status status) {
        return new PolicyEvidence(status, List.of());
    }

    public enum Status {
        NOT_REQUESTED,
        DISABLED,
        INVALID_QUERY,
        NO_MATCH,
        UNAVAILABLE,
        FOUND
    }
}
