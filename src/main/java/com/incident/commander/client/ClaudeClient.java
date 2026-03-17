package com.incident.commander.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.incident.commander.model.IncidentAnalysis;
import com.incident.commander.model.IncidentContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Отправляет агрегированный контекст инцидента в Claude API.
 * Получает структурированный JSON-ответ и десериализует в IncidentAnalysis.
 *
 * API: POST https://api.anthropic.com/v1/messages
 */
@Slf4j
@Component
public class ClaudeClient {

    private static final String ANTHROPIC_VERSION = "2023-06-01";
    private static final String MODEL = "claude-sonnet-4-6";
    private static final int MAX_TOKENS = 2048;

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final Resource promptTemplate;

    public ClaudeClient(
            RestClient.Builder builder,
            ObjectMapper objectMapper,
            @Value("${app.claude.api-key}") String apiKey,
            @Value("classpath:prompts/incident-analysis.txt") Resource promptTemplate) {
        this.objectMapper = objectMapper;
        this.promptTemplate = promptTemplate;
        this.restClient = builder
                .baseUrl("https://api.anthropic.com")
                .defaultHeader("x-api-key", apiKey)
                .defaultHeader("anthropic-version", ANTHROPIC_VERSION)
                .defaultHeader("Content-Type", "application/json")
                .build();
    }

    public IncidentAnalysis analyze(IncidentContext context) {
        try {
            String prompt = buildPrompt(context);
            String requestBody = buildRequestBody(prompt);

            log.debug("Sending {} tokens (approx) to Claude", prompt.length() / 4);

            String response = restClient.post()
                    .uri("/v1/messages")
                    .body(requestBody)
                    .retrieve()
                    .body(String.class);

            return parseResponse(response);
        } catch (Exception e) {
            log.error("Claude API error: {}", e.getMessage());
            return IncidentAnalysis.fallback();
        }
    }

    private String buildPrompt(IncidentContext context) throws Exception {
        String template = promptTemplate.getContentAsString(StandardCharsets.UTF_8);

        return template
                .replace("{{title}}", context.title())
                .replace("{{metrics}}", formatMetrics(context.metrics()))
                .replace("{{sentry}}", formatSentry(context.sentryIssues()))
                .replace("{{logs}}", formatLogs(context.logPatterns()))
                .replace("{{deployments}}", formatDeployments(context.deployments()));
    }

    private String formatMetrics(IncidentContext.MetricsSummary m) {
        return """
                Error rate: %s
                Latency p99: %s
                CPU peak: %s
                Anomaly started: %s
                Firing alerts:
                %s""".formatted(
                m.errorRate(), m.latencyP99(), m.cpuPeak(), m.anomalyStartTime(),
                m.firingAlerts().stream().map(a -> "  - " + a).collect(Collectors.joining("\n"))
        );
    }

    private String formatSentry(List<IncidentContext.SentryIssue> issues) {
        if (issues.isEmpty()) return "No new Sentry issues";
        return issues.stream()
                .map(i -> "[%d events] %s (first seen: %s, at: %s)".formatted(
                        i.eventCount(), i.title(), i.firstSeen(), i.topStackFrame()))
                .collect(Collectors.joining("\n"));
    }

    private String formatLogs(List<IncidentContext.LogPattern> patterns) {
        if (patterns.isEmpty()) return "No error logs found";
        return patterns.stream()
                .map(p -> "[%s x%d] %s".formatted(p.level(), p.count(), p.pattern()))
                .collect(Collectors.joining("\n"));
    }

    private String formatDeployments(List<IncidentContext.Deployment> deployments) {
        if (deployments.isEmpty()) return "No recent deployments";
        return deployments.stream()
                .map(d -> "%s — %s v%s by %s (%s)".formatted(
                        d.deployedAt(), d.service(), d.version(), d.author(), d.changeDescription()))
                .collect(Collectors.joining("\n"));
    }

    private String buildRequestBody(String prompt) throws Exception {
        var request = Map.of(
                "model", MODEL,
                "max_tokens", MAX_TOKENS,
                "messages", List.of(Map.of("role", "user", "content", prompt))
        );
        return objectMapper.writeValueAsString(request);
    }

    private IncidentAnalysis parseResponse(String json) throws Exception {
        ClaudeResponse response = objectMapper.readValue(json, ClaudeResponse.class);

        if (response.content() == null || response.content().isEmpty()) {
            log.warn("Empty content in Claude response");
            return IncidentAnalysis.fallback();
        }

        String text = response.content().get(0).text();

        // Claude может обернуть JSON в markdown блок — убираем
        String cleanJson = text
                .replaceAll("(?s)```json\\s*", "")
                .replaceAll("(?s)```\\s*", "")
                .trim();

        return objectMapper.readValue(cleanJson, IncidentAnalysis.class);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ClaudeResponse(
            @JsonProperty("content") List<ContentBlock> content
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ContentBlock(
            @JsonProperty("type") String type,
            @JsonProperty("text") String text
    ) {}
}
