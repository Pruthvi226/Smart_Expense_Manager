package com.smartexpensemanager.security;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.assertj.core.api.Assertions.*;

class CorrelationIdFilterTest {
    private final CorrelationIdFilter filter = new CorrelationIdFilter();

    @Test void preservesTraceAndRestoresCallerEvenOnFailure() {
        var request = new MockHttpServletRequest("GET", "/api/v1/expenses");
        request.addHeader("X-Correlation-ID", "safe-1.2_a");
        var response = new MockHttpServletResponse();
        try (var ignored = MDC.putCloseable("correlationId", "outer")) {
            assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
                assertThat(MDC.get("correlationId")).isEqualTo("safe-1.2_a");
                throw new IOException();
            })).isInstanceOf(IOException.class);
            assertThat(MDC.get("correlationId")).isEqualTo("outer");
            assertThat(response.getHeader("X-Correlation-ID")).isEqualTo("safe-1.2_a");
        }
    }

    @Test void replacesUnsafeIdsAndCleansThread() throws Exception {
        for (String id : new String[]{"", "a".repeat(65), "id\nforged", "bad\"quote"}) {
            var request = new MockHttpServletRequest("POST", "/api/v1/expenses");
            request.addHeader("X-Correlation-ID", id);
            var response = new MockHttpServletResponse();
            filter.doFilter(request, response, (req, res) -> {});
            assertThat(response.getHeader("X-Correlation-ID")).matches("[a-f0-9-]{36}");
            assertThat(MDC.get("correlationId")).isNull();
        }
    }
}
