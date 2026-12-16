package com.ecommerce.rma.service;

import com.ecommerce.rma.dto.ReturnAnalysis;
import com.ecommerce.rma.dto.ReturnRequest;
import com.ecommerce.rma.dto.ReturnResponse;
import com.ecommerce.rma.event.ReturnApprovedEvent;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import static com.ecommerce.rma.config.KafkaLocalConfig.RETURNS_TOPIC;

/**
 * Core business logic for the AI-powered Return Merchandise Authorization engine.
 *
 * <p>This service orchestrates a two-step AI pipeline:
 * <ol>
 *   <li><b>Step 3 – Complaint Analysis:</b> Uses a plain {@code ChatClient} call with a
 *       {@link BeanOutputConverter} to parse the customer's free-text complaint into a
 *       structured {@link ReturnAnalysis} record.</li>
 *   <li><b>Step 4 – Policy Check (RAG):</b> Uses a second {@code ChatClient} call with a
 *       {@link QuestionAnswerAdvisor} to ask the AI whether the analysed return warrants a
 *       refund, grounding its answer in the return-policy documents stored in the
 *       {@link VectorStore}.</li>
 * </ol>
 *
 * <p><b>Stand-out: human-in-the-loop for ambiguous cases.</b> The policy check can
 * return one of three outcomes, not just a binary approve/deny: {@code APPROVED},
 * {@code DENIED}, or {@code PENDING}. A complaint the AI can't confidently resolve
 * either way is routed to {@code PENDING} rather than being auto-denied, so a human
 * agent can review it. Both {@code APPROVED} and {@code PENDING} outcomes publish a
 * {@link ReturnApprovedEvent} to Kafka (Step 5) so they're visible on the dashboard;
 * clear {@code DENIED} outcomes are not published.
 */
@Service
public class RmaService {

    /**
     * The three outcomes a return request can resolve to. {@code approved} controls
     * the boolean returned to the caller in {@link ReturnResponse}; {@code publishable}
     * controls whether a {@link ReturnApprovedEvent} is sent to Kafka.
     */
    private enum Decision {
        APPROVED(true, true),
        PENDING(false, true),
        DENIED(false, false);

        private final boolean approved;
        private final boolean publishable;

        Decision(boolean approved, boolean publishable) {
            this.approved = approved;
            this.publishable = publishable;
        }
    }

    private final ChatClient chatClient;
    private final VectorStore vectorStore;
    private final KafkaTemplate<String, Object> kafkaTemplate;

    /**
     * Constructor injection. Spring Boot auto-configures:
     * <ul>
     *   <li>{@code ChatClient.Builder} – wired to OpenAI via the API key in
     *       {@code application.properties}</li>
     *   <li>{@code VectorStore} – the in-memory store seeded with policy text in
     *       {@link com.ecommerce.rma.config.AiConfig}</li>
     *   <li>{@code KafkaTemplate} – wired to the embedded broker started in
     *       {@link com.ecommerce.rma.config.KafkaLocalConfig}</li>
     * </ul>
     */
    public RmaService(ChatClient.Builder chatClientBuilder,
                      VectorStore vectorStore,
                      KafkaTemplate<String, Object> kafkaTemplate) {
        this.chatClient = chatClientBuilder.build();
        this.vectorStore = vectorStore;
        this.kafkaTemplate = kafkaTemplate;
    }

    /**
     * Processes a customer return request end-to-end.
     *
     * @param request the incoming request containing customerId and complaintText
     * @return a {@link ReturnResponse} with an approval decision and reason
     */
    public ReturnResponse processReturn(ReturnRequest request) {

        if (isMockMode()) {
            return processReturnMock(request);
        }

        // =======================================================================
        // Step 3 – Structured AI Output: Complaint Analysis
        // =======================================================================
        BeanOutputConverter<ReturnAnalysis> converter = new BeanOutputConverter<>(ReturnAnalysis.class);

        String prompt = """
            Analyse the following customer complaint and classify it.
            %s
            Complaint: %s
            """.formatted(converter.getFormat(), request.complaintText());

        String rawJson = chatClient.prompt()
            .user(prompt)
            .call()
            .content();

        ReturnAnalysis analysis = converter.convert(rawJson);

        // =======================================================================
        // Step 4 – Retrieval-Augmented Generation: Policy Check
        // =======================================================================
        QuestionAnswerAdvisor policyAdvisor = QuestionAnswerAdvisor.builder(vectorStore).build();

        String policyQuestion = """
            Based on the company return policy, should this return be approved?
            Item type  : %s
            Is defective: %s
            Customer sentiment: %s
            Answer with 'APPROVED', 'DENIED', or 'PENDING' (if the case is ambiguous
            and should be reviewed by a human agent instead of auto-decided),
            followed by a brief reason.
            """.formatted(analysis.itemType(), analysis.isDefective(), analysis.sentiment());

        String policyDecision = chatClient.prompt()
            .user(policyQuestion)
            .advisors(policyAdvisor)
            .call()
            .content();

        Decision decision = classifyDecision(policyDecision);

        // =======================================================================
        // Step 5 – Kafka Event Publishing (APPROVED and PENDING, not DENIED)
        // =======================================================================
        publishIfNeeded(decision, request, analysis.itemType(), policyDecision);

        return new ReturnResponse(decision.approved, policyDecision);
    }

    /**
     * Classifies the AI's free-text policy decision into one of the three outcomes.
     * Anything that doesn't clearly start with APPROVED or DENIED is treated as
     * PENDING, so an uncertain/malformed AI response degrades to human review
     * rather than being silently auto-denied.
     */
    private static Decision classifyDecision(String policyDecisionText) {
        if (policyDecisionText == null) {
            return Decision.PENDING;
        }
        String upper = policyDecisionText.toUpperCase();
        if (upper.startsWith("APPROVED")) {
            return Decision.APPROVED;
        }
        if (upper.startsWith("DENIED")) {
            return Decision.DENIED;
        }
        return Decision.PENDING;
    }

    /**
     * Publishes a {@link ReturnApprovedEvent} to Kafka for APPROVED and PENDING
     * decisions. DENIED decisions are not published — they never appear on the
     * dashboard.
     */
    private void publishIfNeeded(Decision decision, ReturnRequest request, String itemType, String reason) {
        if (decision.publishable) {
            var event = new ReturnApprovedEvent(
                request.customerId(),
                itemType,
                reason,
                decision.name()
            );
            kafkaTemplate.send(RETURNS_TOPIC, request.customerId(), event);
        }
    }

    /**
     * Returns true when no real OpenAI key is configured (offline / local dev mode).
     */
    private static boolean isMockMode() {
        String apiKey = System.getenv("OPENAI_API_KEY");
        return apiKey == null || apiKey.trim().isEmpty() || "mock-key".equalsIgnoreCase(apiKey.trim());
    }

    /**
     * Heuristic mock pipeline for end-to-end wiring without a live OpenAI API key.
     * Uses simple keyword rules aligned with policy-seed.txt.
     *
     * <p>Good-to-have: replace with a {@code @Profile("mock")} bean or Spring AI
     * test double for richer, configurable mock responses.
     */
    private ReturnResponse processReturnMock(ReturnRequest request) {
        String complaint = request.complaintText().toLowerCase();

        boolean changeOfMind = complaint.contains("changed my mind") || complaint.contains("change of mind");
        boolean defective = complaint.contains("broken") || complaint.contains("cracked")
                || complaint.contains("defect") || complaint.contains("torn")
                || complaint.contains("zipper") || complaint.contains("screen");

        String itemType = complaint.contains("laptop") || complaint.contains("phone")
                || complaint.contains("screen") || complaint.contains("electronic")
                ? "electronics"
                : complaint.contains("jacket") || complaint.contains("shirt") || complaint.contains("clothing")
                ? "clothing"
                : "general";

        ReturnAnalysis analysis = new ReturnAnalysis(
                defective ? "NEGATIVE" : "NEUTRAL",
                defective,
                itemType
        );

        Decision decision;
        String policyDecision;
        if (changeOfMind) {
            decision = Decision.DENIED;
            policyDecision = "DENIED: Change-of-mind returns are not accepted per company policy.";
        } else if (defective) {
            decision = Decision.APPROVED;
            policyDecision = "APPROVED: Defective " + analysis.itemType()
                    + " item eligible for refund per policy guidelines.";
        } else {
            decision = Decision.PENDING;
            policyDecision = "PENDING: Complaint doesn't clearly describe a qualifying defect or a "
                    + "change of mind — routed to a human agent for review.";
        }

        publishIfNeeded(decision, request, analysis.itemType(), policyDecision);

        return new ReturnResponse(decision.approved, policyDecision);
    }
}
