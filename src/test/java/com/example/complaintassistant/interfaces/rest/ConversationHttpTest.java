package com.example.complaintassistant.interfaces.rest;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.complaintassistant.domain.model.ConversationContextHit;
import com.example.complaintassistant.domain.model.PolicyEvidence;
import com.example.complaintassistant.domain.model.PolicyEvidence.Status;
import com.example.complaintassistant.service.ComplaintService;
import com.example.complaintassistant.service.ConversationService;
import com.example.complaintassistant.service.ConversationService.Reply;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = ConversationController.class)
class ConversationHttpTest {
    private static final String PATH = "/api/v1/complaint-assistant/messages";

    @Autowired MockMvc http;
    @MockitoBean ConversationService conversations;
    @MockitoBean ComplaintService complaints;

    @Test
    void postReturnsTheAnswerWithoutAnotherRequest() throws Exception {
        when(conversations.send("alice", null, "查询进度"))
                .thenReturn(
                        new Reply(
                                "d900cf76-babb-4ff7-a1ee-2b7aa9201565",
                                "请提供投诉单号",
                                null,
                                PolicyEvidence.empty(Status.NOT_REQUESTED),
                                null));
        http.perform(
                        post(PATH)
                                .header("X-User-Id", "alice")
                                .contentType("application/json")
                                .content("{\"content\":\"查询进度\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reply").value("请提供投诉单号"))
                .andExpect(jsonPath("$.data.policyEvidence.status").value("NOT_REQUESTED"));
    }

    @Test
    void uppercaseSessionIdUsesTheSameConversationKey() throws Exception {
        String sessionId = "d900cf76-babb-4ff7-a1ee-2b7aa9201565";
        when(conversations.send("alice", sessionId, "C1001"))
                .thenReturn(
                        new Reply(
                                sessionId,
                                "正在处理",
                                null,
                                PolicyEvidence.empty(Status.NOT_REQUESTED),
                                null));
        http.perform(
                        post(PATH)
                                .header("X-User-Id", "alice")
                                .contentType("application/json")
                                .content(
                                        """
                                        {"content":"C1001","sessionId":"D900CF76-BABB-4FF7-A1EE-2B7AA9201565"}
                                        """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sessionId").value(sessionId));
        verify(conversations).send("alice", sessionId, "C1001");
    }

    @Test
    void contextSearchUsesTheCallerAndSessionFromTheRequest() throws Exception {
        String sessionId = "d900cf76-babb-4ff7-a1ee-2b7aa9201565";
        String path = "/api/v1/complaint-assistant/sessions/" + sessionId + "/context/search";
        when(conversations.searchContext("alice", sessionId, "(B区)"))
                .thenReturn(List.of(new ConversationContextHit("阳台窗框有渗水 (B区)。")));
        http.perform(
                        post(path)
                                .header("X-User-Id", "alice")
                                .contentType("application/json")
                                .content("{\"keyword\":\"(B区)\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].content").value("阳台窗框有渗水 (B区)。"));
        http.perform(
                        post(path)
                                .header("X-User-Id", "alice")
                                .contentType("application/json")
                                .content("{\"keyword\":\"  \"}"))
                .andExpect(status().isBadRequest());
        verify(conversations).searchContext("alice", sessionId, "(B区)");
        verifyNoMoreInteractions(conversations);
    }

    @Test
    void reminderDecisionRequiresAnExplicitActionAndPreservesDraftContent() throws Exception {
        String path =
                "/api/v1/complaint-assistant/sessions/d900cf76-babb-4ff7-a1ee-2b7aa9201565"
                        + "/reminders/3a980c27-8182-41e2-90ac-d09a4912442a/decision";
        for (String content :
                List.of(
                        "{}",
                        "{\"decision\":\"UNKNOWN\"}",
                        "{\"decision\":0}",
                        "{\"decision\":\"0\"}",
                        "{\"decision\":\"CONFIRM\",\"content\":\"替换正文\"}")) {
            http.perform(
                            post(path)
                                    .header("X-User-Id", "alice")
                                    .contentType("application/json")
                                    .content(content))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(conversations, complaints);
    }

    @Test
    void missingUserIdOrMalformedRequestNeverReachesAgent() throws Exception {
        http.perform(post(PATH).contentType("application/json").content("{\"content\":\"查询进度\"}"))
                .andExpect(status().isBadRequest());
        for (String content :
                new String[] {
                    "{}",
                    "{\"content\":\" \"}",
                    "{\"content\":\"abc\\u0000def\"}",
                    "{\"content\":\"有效内容\",\"sessionId\":\"invalid\"}",
                    "{\"content\":\"查询进度\",\"complaintId\":\"C1001\"}"
                }) {
            http.perform(
                            post(PATH)
                                    .header("X-User-Id", "alice")
                                    .contentType("application/json")
                                    .content(content))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(conversations);
    }
}
