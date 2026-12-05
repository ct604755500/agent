package com.example.complaintassistant.common.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestTraceFilterTest {
    @Test
    void traceIdIsAvailableDuringRequestAndClearedAfterward() throws Exception {
        RequestTraceFilter filter = new RequestTraceFilter();
        MockHttpServletRequest request =
                new MockHttpServletRequest("POST", "/api/v1/complaint-assistant/messages");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(
                request,
                response,
                (ignoredRequest, ignoredResponse) -> {
                    assertNotNull(MDC.get("traceId"));
                    assertEquals(MDC.get("traceId"), response.getHeader("X-Trace-Id"));
                });

        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertNull(MDC.get("traceId"));
    }
}
