package com.example.jfr.monitoring.service;

import com.example.jfr.common.AnomalyDecision;
import com.example.jfr.common.AvailableAction;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

@Service
public class AiAnalysisService {

    private final String provider;
    private final String ollamaUrl;
    private final String model;
    private final RestTemplate restTemplate;
    private final ObjectMapper mapper;

    public AiAnalysisService(
            @Value("${app.ai.provider:simulated}") String provider,
            @Value("${app.ai.ollama-url:http://localhost:11434}") String ollamaUrl,
            @Value("${app.ai.model:llama3.1:8b}") String model,
            RestTemplate restTemplate,
            ObjectMapper mapper) {
        this.provider = provider;
        this.ollamaUrl = ollamaUrl;
        this.model = model;
        this.restTemplate = restTemplate;
        this.mapper = mapper;
    }

    public AnomalyDecision analyze(List<AvailableAction> actions, String aggregatedJfrData) {
        var systemPrompt = buildSystemPrompt(actions);
        var userPrompt = buildUserPrompt(aggregatedJfrData);
        return callLlm(systemPrompt, userPrompt);
    }

    private String buildSystemPrompt(List<AvailableAction> actions) {
        return """
            You are a JFR Performance Analyst for continuous monitoring.
            Analyze JFR metrics and detect anomalies. Track trends over time.
            Available actions you can take:
            %s
            Always respond with raw JSON only, no markdown or explanation:
            {"serviceName": "...", "action": "...", "reason": "..."}
            If everything is normal, return action: "none".
            """.formatted(formatActions(actions));
    }

    private String buildUserPrompt(String jfrData) {
        return """
            Analyze the following JFR event data for performance issues:
            %s
            """.formatted(jfrData);
    }

    private String formatActions(List<AvailableAction> actions) {
        var sb = new StringBuilder();
        for (var a : actions) {
            sb.append("  - service=").append(a.serviceName())
              .append(", action=").append(a.actionName())
              .append(": ").append(a.description()).append("\n");
        }
        return sb.toString();
    }

    private AnomalyDecision callLlm(String systemPrompt, String userPrompt) {
        if ("ollama".equals(provider)) {
            Exception lastError = null;
            int maxRetries = 5;
            long baseDelay = 2000;
            for (int i = 0; i < maxRetries; i++) {
                try {
                    return ollamaAnalysis(systemPrompt, userPrompt);
                } catch (Exception e) {
                    lastError = e;
                    if (i < maxRetries - 1) {
                        long delay = baseDelay * (long) Math.pow(2, i);
                        System.out.println("Ollama call failed (attempt " + (i + 1) + "/" + maxRetries
                            + "), retrying in " + delay + "ms: " + e.getMessage());
                        try { Thread.sleep(delay); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                    }
                }
            }
            System.out.println("Ollama call failed after " + maxRetries + " attempts, falling back to simulated: " + lastError.getMessage());
        }
        return simulatedAnalysis(userPrompt);
    }

    private AnomalyDecision ollamaAnalysis(String systemPrompt, String userPrompt) {
        var body = Map.of(
            "model", model,
            "stream", false,
            "format", "json",
            "messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)
            )
        );

        try {
            var responseJson = restTemplate.postForEntity(
                ollamaUrl + "/api/chat", body, String.class);

            var root = mapper.readTree(responseJson.getBody());
            var content = root.get("message").get("content").asText();

            var decision = mapper.readValue(content, AnomalyDecision.class);
            System.out.println("Ollama decision: " + decision);
            return decision;
        } catch (Exception e) {
            System.out.println("Ollama API call failed: " + e.getMessage());
            throw new RuntimeException("Ollama analysis failed", e);
        }
    }

    private AnomalyDecision simulatedAnalysis(String userPrompt) {
        if (userPrompt.contains("GCUsage") && userPrompt.contains("avg=")) {
            var avgMatch = java.util.regex.Pattern.compile("GCUsage.*?avg=([\\d.]+)")
                .matcher(userPrompt);
            if (avgMatch.find()) {
                double avgGc = Double.parseDouble(avgMatch.group(1));
                if (avgGc > 500) {
                    return new AnomalyDecision("order-service", "setBatchEnabled(true)",
                        "High GC usage (%.0f MB) detected. Enabling batch to reduce allocation pressure.".formatted(avgGc));
                }
            }
        }
        return new AnomalyDecision("all", "none", "All metrics within normal range");
    }
}
