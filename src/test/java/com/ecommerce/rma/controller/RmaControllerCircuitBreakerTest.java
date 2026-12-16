package com.ecommerce.rma.controller;

import com.ecommerce.rma.dto.ReturnRequest;
import com.ecommerce.rma.service.RmaService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Full-context test proving the Resilience4j {@code @CircuitBreaker} on
 * {@link RmaController} actually reroutes a failing call to
 * {@code submitReturnFallback} over a <em>real HTTP request</em>.
 *
 * <p>This complements, rather than replaces, the lightweight tests in
 * {@link RmaControllerTest}. Those use {@code standaloneSetup(rmaController)} with a
 * plain Mockito-constructed controller — fast, but with no Spring AOP proxy around
 * it, so {@code @CircuitBreaker} is never woven in there and can't reroute a call
 * over HTTP in that test.
 *
 * <p>Here, {@code @SpringBootTest} loads the full application context (including the
 * Resilience4j aspect), so the controller bean MockMvc dispatches to really is
 * circuit-breaker-proxied. {@link RmaService} is replaced with {@code @MockitoBean}
 * so no OpenAI/Kafka call happens — only the circuit breaker's routing behavior is
 * under test.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:rma-test-cb-db;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
class RmaControllerCircuitBreakerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private RmaService rmaService;

    @Test
    void submitReturn_whenServiceThrows_circuitBreakerRoutesToFallbackOver503() throws Exception {
        when(rmaService.processReturn(any(ReturnRequest.class)))
                .thenThrow(new RuntimeException("OpenAI API unavailable"));

        String jsonPayload = """
                {
                    "customerId": "CUST-OUTAGE",
                    "complaintText": "My blender stopped working."
                }
                """;

        mockMvc.perform(post("/api/returns")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonPayload))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.approved").value(false));
    }
}
