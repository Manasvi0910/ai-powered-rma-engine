package com.ecommerce.rma.service;

import com.ecommerce.rma.dto.ReturnRequest;
import com.ecommerce.rma.dto.ReturnResponse;
import com.ecommerce.rma.event.ReturnApprovedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.kafka.core.KafkaTemplate;

import static com.ecommerce.rma.config.KafkaLocalConfig.RETURNS_TOPIC;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Unit tests for {@link RmaService}'s mock-mode decision logic — no Spring context,
 * no embedded Kafka broker, no OpenAI calls. These run through the real
 * {@code processReturn} entry point, which falls back to the deterministic keyword
 * heuristics in {@code processReturnMock} whenever {@code OPENAI_API_KEY} is unset —
 * the same convention this project's whole test suite and {@code testing.md} assume
 * (run with {@code env -u OPENAI_API_KEY mvn test}).
 *
 * <p>Covers the stand-out "human-in-the-loop" extension: an ambiguous complaint
 * (neither a clear defect nor a clear change of mind) resolves to {@code PENDING}
 * instead of being auto-denied, and is still published to Kafka so a human agent
 * can review it on the dashboard. The original APPROVED/DENIED paths are re-verified
 * here too, to confirm the new PENDING branch didn't change their behavior.
 */
@ExtendWith(MockitoExtension.class)
class RmaServiceMockModeTest {

    @Mock
    private ChatClient.Builder chatClientBuilder;

    @Mock
    private VectorStore vectorStore;

    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;

    private RmaService newService() {
        return new RmaService(chatClientBuilder, vectorStore, kafkaTemplate);
    }

    @Test
    void ambiguousComplaint_resolvesToPendingAndIsPublished() {
        RmaService service = newService();
        ReturnRequest request = new ReturnRequest("CUST-AMBIGUOUS",
                "I'm not thrilled with this product, it's just not what I hoped for.");

        ReturnResponse response = service.processReturn(request);

        assertFalse(response.approved(), "PENDING should not be reported as approved yet");
        assertTrue(response.reason().startsWith("PENDING"), "expected a PENDING reason, got: " + response.reason());

        verify(kafkaTemplate).send(eq(RETURNS_TOPIC), eq("CUST-AMBIGUOUS"), any(ReturnApprovedEvent.class));
    }

    @Test
    void defectiveComplaint_stillResolvesToApproved() {
        RmaService service = newService();
        ReturnRequest request = new ReturnRequest("CUST-DEFECTIVE",
                "The zipper on this jacket is completely broken and tore the fabric.");

        ReturnResponse response = service.processReturn(request);

        assertTrue(response.approved());
        assertTrue(response.reason().startsWith("APPROVED"));
        verify(kafkaTemplate).send(eq(RETURNS_TOPIC), eq("CUST-DEFECTIVE"), any(ReturnApprovedEvent.class));
    }

    @Test
    void changeOfMindComplaint_stillResolvesToDeniedAndIsNotPublished() {
        RmaService service = newService();
        ReturnRequest request = new ReturnRequest("CUST-CHANGEOFMIND",
                "I changed my mind about this jacket and want to return it.");

        ReturnResponse response = service.processReturn(request);

        assertFalse(response.approved());
        assertTrue(response.reason().startsWith("DENIED"));
        verifyNoInteractions(kafkaTemplate);
    }
}
