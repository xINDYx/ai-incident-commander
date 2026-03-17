package com.incident.commander.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.incident.commander.model.IncidentAnalysis;
import com.incident.commander.model.IncidentAnalysis.Hypothesis;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Публикует результаты анализа в Slack.
 *
 * Используются два механизма:
 * 1. webhookUrl    — Incoming Webhook (настраивается в Slack App → Incoming Webhooks)
 * 2. responseUrl   — URL из slash command (ответ на конкретную команду пользователя)
 *
 * Настройка Slack App: https://api.slack.com/apps
 * Нужно создать App, добавить Incoming Webhooks и Slash Commands.
 */
@Slf4j
@Component
public class SlackClient {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String webhookUrl;

    public SlackClient(
            RestClient.Builder builder,
            ObjectMapper objectMapper,
            @Value("${app.slack.webhook-url}") String webhookUrl) {
        this.objectMapper = objectMapper;
        this.webhookUrl = webhookUrl;
        this.restClient = builder.build();
    }

    /** Немедленное подтверждение получения slash command (отвечаем за 3 секунды). */
    public void sendAck(String responseUrl, String incidentTitle) {
        sendToUrl(responseUrl, buildAckPayload(incidentTitle));
    }

    /** Полный анализ — в общий канал через webhook. */
    public void sendAnalysis(IncidentAnalysis analysis, String incidentTitle, int incidentNumber) {
        sendToUrl(webhookUrl, buildAnalysisPayload(analysis, incidentTitle, incidentNumber));
    }

    /** Полный анализ — ответ на конкретную slash command через responseUrl. */
    public void sendAnalysisToUser(String responseUrl, IncidentAnalysis analysis,
                                   String incidentTitle, int incidentNumber) {
        sendToUrl(responseUrl, buildAnalysisPayload(analysis, incidentTitle, incidentNumber));
    }

    private void sendToUrl(String url, Map<String, Object> payload) {
        try {
            String body = objectMapper.writeValueAsString(payload);
            restClient.post()
                    .uri(url)
                    .header("Content-Type", "application/json")
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            log.error("Failed to send Slack message: {}", e.getMessage());
        }
    }

    private Map<String, Object> buildAckPayload(String incidentTitle) {
        return Map.of(
                "response_type", "in_channel",
                "text", ":hourglass_flowing_sand: Анализирую инцидент: *%s*\nРезультат будет готов через ~60-90 секунд..."
                        .formatted(incidentTitle)
        );
    }

    private Map<String, Object> buildAnalysisPayload(IncidentAnalysis analysis,
                                                      String title, int incidentNumber) {
        String text = formatAnalysis(analysis, title, incidentNumber);
        return Map.of(
                "response_type", "in_channel",
                "text", text
        );
    }

    private String formatAnalysis(IncidentAnalysis analysis, String title, int num) {
        var sb = new StringBuilder();

        sb.append(":red_circle: *Инцидент #%d | %s*\n\n".formatted(num, title));

        sb.append("*:chart_with_upwards_trend: ВЛИЯНИЕ*\n");
        sb.append(analysis.impact()).append("\n\n");

        if (!analysis.timeline().isEmpty()) {
            sb.append("*:clock1: TIMELINE*\n");
            analysis.timeline().forEach(e ->
                    sb.append("`%s` — %s\n".formatted(e.time(), e.event())));
            sb.append("\n");
        }

        if (!analysis.hypotheses().isEmpty()) {
            sb.append("*:dart: ГИПОТЕЗЫ ROOT CAUSE*\n");
            int i = 1;
            for (Hypothesis h : analysis.hypotheses()) {
                int pct = (int) (h.confidence() * 100);
                sb.append("%d. [*%d%%*] %s\n".formatted(i++, pct, h.description()));
                h.evidence().forEach(ev -> sb.append("   • %s\n".formatted(ev)));
                if (h.action() != null && !h.action().isBlank()) {
                    sb.append("   :arrow_right: `%s`\n".formatted(h.action()));
                }
                sb.append("\n");
            }
        }

        if (!analysis.immediateActions().isEmpty()) {
            sb.append("*:zap: НЕМЕДЛЕННЫЕ ДЕЙСТВИЯ*\n");
            int i = 1;
            for (String action : analysis.immediateActions()) {
                sb.append("%d. %s\n".formatted(i++, action));
            }
        }

        return sb.toString();
    }
}
