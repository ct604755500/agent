package com.example.complaintassistant.infrastructure.context;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.InMemoryAgentStateStore;
import org.junit.jupiter.api.Test;

class OpenVikingStateStoreTest {
    @Test
    void requiresSavedStateToRecognizeAConversation() {
        OpenVikingClient client = mock(OpenVikingClient.class);
        String root = "viking://~/resources/complaints";
        String sessionId = "session";
        String directory = root + "/_anonymous/" + sessionId;
        String stateFile = directory + "/agent_state.txt";
        when(client.root()).thenReturn(root);
        when(client.exists(directory)).thenReturn(true);
        InMemoryAgentStateStore legacy = new InMemoryAgentStateStore();
        OpenVikingStateStore store = new OpenVikingStateStore(client, legacy, new ObjectMapper());

        assertFalse(store.exists(null, sessionId));

        when(client.exists(stateFile)).thenReturn(true);
        assertTrue(store.exists(null, sessionId));

        when(client.exists(stateFile)).thenReturn(false);
        legacy.save(
                null,
                sessionId,
                OpenVikingStateStore.AGENT_STATE_KEY,
                AgentState.builder().sessionId(sessionId).build());
        assertTrue(store.exists(null, sessionId));
    }
}
