package com.example.complaintassistant.infrastructure.context;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class OpenVikingClientTest {
    @Test
    void sendsLiteralSearchWithinTheRequestedLinePrefix() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://openviking.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        OpenVikingClient client = new OpenVikingClient(builder.build(), "complaints");
        String uri = client.root() + "/alice/session/agent_state.txt";
        server.expect(requestTo("http://openviking.test/api/v1/search/grep"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.uri").value(uri))
                .andExpect(
                        jsonPath("$.pattern")
                                .value("^USER .*\\(B区\\) \\[3\\] C:\\\\x A\\+B\\? \\$9"))
                .andExpect(jsonPath("$.case_insensitive").value(true))
                .andExpect(jsonPath("$.node_limit").value(10))
                .andRespond(
                        withSuccess(
                                "{\"status\":\"ok\",\"result\":{\"matches\":[]}}",
                                MediaType.APPLICATION_JSON));

        client.grepLinesContaining(uri, "USER ", "(B区) [3] C:\\x A+B? $9", 10).orElseThrow();
        server.verify();
    }

    @Test
    void namespaceMustBeOneSafePathSegment() {
        RestClient http = RestClient.create();
        assertEquals(
                "viking://~/resources/Tenant_01", new OpenVikingClient(http, "Tenant_01").root());
        for (String namespace :
                List.of(
                        "",
                        "..",
                        "team/subdir",
                        "team\\subdir",
                        "team%2Fsubdir",
                        "a".repeat(129))) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new OpenVikingClient(http, namespace),
                    namespace);
        }
    }
}
