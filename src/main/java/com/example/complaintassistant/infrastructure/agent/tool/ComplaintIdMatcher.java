package com.example.complaintassistant.infrastructure.agent.tool;

import io.agentscope.core.message.MsgRole;
import io.agentscope.core.state.AgentState;

/** 查单和催办工具共用的单号来源校验。 */
final class ComplaintIdMatcher {
    private ComplaintIdMatcher() {}

    /** 返回用户原话中的完整单号，找不到完整匹配时返回 null。 */
    static String mentionedId(String complaintId, AgentState agentState) {
        if (agentState == null || complaintId == null || complaintId.isBlank()) {
            return null;
        }
        String id = complaintId.strip();
        boolean mentioned =
                agentState.getContext().stream()
                        .filter(message -> message.getRole() == MsgRole.USER)
                        .anyMatch(message -> containsIdentifier(message.getTextContent(), id));
        return mentioned ? id : null;
    }

    /** 按原样匹配完整的业务编号。 */
    private static boolean containsIdentifier(String message, String id) {
        for (int start = message.indexOf(id); start >= 0; start = message.indexOf(id, start + 1)) {
            int end = start + id.length();
            if ((start == 0 || !continuesIdentifier(message.charAt(start - 1)))
                    && (end == message.length() || !continuesIdentifier(message.charAt(end)))) {
                return true;
            }
        }
        return false;
    }

    /** 防止把长编号的一段当成完整编号，同时支持中文贴着编号输入。 */
    private static boolean continuesIdentifier(char character) {
        return (character < 128 && Character.isLetterOrDigit(character))
                || character == '-'
                || character == '_';
    }
}
