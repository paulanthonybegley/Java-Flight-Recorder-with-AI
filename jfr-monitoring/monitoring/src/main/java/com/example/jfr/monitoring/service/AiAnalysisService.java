package com.example.jfr.monitoring.service;

import com.example.jfr.common.AnomalyDecision;
import com.example.jfr.common.AvailableAction;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

@Service
public class AiAnalysisService {

    private final List<AvailableAction> availableActions;

    public AiAnalysisService(@Value("${spring.application.name:jfr-monitoring}") String appName) {
        this.availableActions = List.of(
            new AvailableAction("order-service", "setBatchEnabled(true)",
                "Enable batch processing to reduce per-request overhead"),
            new AvailableAction("order-service", "setBatchSize(int)",
                "Adjust batch size to control memory vs throughput"),
            new AvailableAction("order-service", "processNow",
                "Trigger immediate processing of queued items")
        );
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
            Respond with a JSON object: {"serviceName": "...", "action": "...", "reason": "..."}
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
        var apiKey = System.getenv("AI_API_KEY");
        if (apiKey == null || apiKey.isBlank() || apiKey.equals("dummy-key")) {
            return simulatedAnalysis(userPrompt);
        }
        return realLlmCall(systemPrompt, userPrompt);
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

    private AnomalyDecision realLlmCall(String systemPrompt, String userPrompt) {

        return new AnomalyDecision("all", "none", "AI analysis skipped");
    }
}
