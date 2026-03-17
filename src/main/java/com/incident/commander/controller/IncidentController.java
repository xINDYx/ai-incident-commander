package com.incident.commander.controller;

import com.incident.commander.model.IncidentAnalysis;
import com.incident.commander.service.IncidentOrchestrator;
import com.incident.commander.client.SlackClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/incidents")
@RequiredArgsConstructor
public class IncidentController {

    private final IncidentOrchestrator orchestrator;
    private final SlackClient slackClient;

    /**
     * Slack Slash Command endpoint.
     *
     * Slack ожидает ответ за 3 секунды — сразу возвращаем ACK,
     * анализ запускаем асинхронно в фоне.
     *
     * Настройка в Slack App:
     *   Slash Commands → /incident → Request URL: https://your-host/api/incidents/slack/command
     *
     * Slack отправляет POST с form-encoded полями:
     *   command=/incident, text="API latency spike", response_url=..., user_name=...
     */
    @PostMapping(value = "/slack/command", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<Map<String, Object>> slackCommand(
            @RequestParam(defaultValue = "") String command,
            @RequestParam(defaultValue = "incident") String text,
            @RequestParam(name = "response_url", defaultValue = "") String responseUrl,
            @RequestParam(name = "user_name", defaultValue = "unknown") String userName) {

        log.info("Slack command from @{}: {} {}", userName, command, text);

        String title = text.isBlank() ? "Production incident" : text;

        // 1. Немедленно отвечаем ACK (иначе Slack покажет "timeout")
        slackClient.sendAck(responseUrl, title);

        // 2. Запускаем анализ в фоне (virtual thread через @Async)
        orchestrator.analyzeAsync(title, responseUrl);

        // 3. HTTP 200 — Slack требует 200, тело игнорируется (мы уже послали ACK выше)
        return ResponseEntity.ok(Map.of(
                "response_type", "ephemeral",
                "text", ":hourglass: Анализирую инцидент..."
        ));
    }

    /**
     * REST endpoint для запуска анализа без Slack.
     * Удобно для тестирования через curl или Postman.
     *
     * POST /api/incidents/analyze
     * {"title": "API latency spike"}
     *
     * Возвращает полный анализ синхронно.
     */
    @PostMapping("/analyze")
    public ResponseEntity<IncidentAnalysis> analyze(@RequestBody AnalyzeRequest request) {
        log.info("Manual analysis request: {}", request.title());
        IncidentAnalysis analysis = orchestrator.analyzeSynchronously(request.title());
        return ResponseEntity.ok(analysis);
    }

    /**
     * Health check.
     * GET /api/incidents/health
     */
    @GetMapping("/health")
    public ResponseEntity<Map<String, String>> health() {
        return ResponseEntity.ok(Map.of("status", "UP"));
    }

    public record AnalyzeRequest(String title) {}
}
