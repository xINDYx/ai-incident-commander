package com.incident.commander.service;

import com.incident.commander.client.*;
import com.incident.commander.model.IncidentAnalysis;
import com.incident.commander.model.IncidentContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Главный оркестратор инцидента.
 *
 * Алгоритм:
 * 1. Запускаем сбор данных из 4 источников ПАРАЛЛЕЛЬНО (virtual threads)
 * 2. Ждём все 4 результата (graceful degradation — если один упал, продолжаем)
 * 3. Отправляем агрегированный контекст в Claude
 * 4. Постим результат в Slack
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IncidentOrchestrator {

    private final GrafanaClient grafanaClient;
    private final SentryClient sentryClient;
    private final LokiClient lokiClient;
    private final GitHubClient gitHubClient;
    private final ClaudeClient claudeClient;
    private final SlackClient slackClient;
    private final Executor taskExecutor;

    private final AtomicInteger incidentCounter = new AtomicInteger(1000);

    /**
     * Асинхронный запуск анализа — вызывается из контроллера.
     * Контроллер сразу возвращает ACK в Slack, этот метод работает в фоне.
     *
     * @param title       заголовок инцидента (из slash команды)
     * @param responseUrl URL для ответа в Slack (из slash команды)
     */
    @Async("taskExecutor")
    public void analyzeAsync(String title, String responseUrl) {
        int incidentNumber = incidentCounter.incrementAndGet();
        log.info("Starting incident #{} analysis: {}", incidentNumber, title);

        long startMs = System.currentTimeMillis();

        try {
            IncidentContext context = collectDataInParallel(title);
            log.info("Data collected in {}ms", System.currentTimeMillis() - startMs);

            IncidentAnalysis analysis = claudeClient.analyze(context);
            log.info("LLM analysis done in {}ms", System.currentTimeMillis() - startMs);

            // Отправляем полный анализ туда, откуда пришла команда
            slackClient.sendAnalysisToUser(responseUrl, analysis, title, incidentNumber);
            // + дублируем в общий канал инцидентов через webhook
            slackClient.sendAnalysis(analysis, title, incidentNumber);

            log.info("Incident #{} analysis completed in {}ms", incidentNumber,
                    System.currentTimeMillis() - startMs);
        } catch (Exception e) {
            log.error("Incident #{} analysis failed: {}", incidentNumber, e.getMessage(), e);
            slackClient.sendAnalysisToUser(responseUrl,
                    IncidentAnalysis.fallback(), title, incidentNumber);
        }
    }

    /**
     * Синхронный вариант — для REST endpoint /api/incidents/analyze
     * (используется для тестирования без Slack).
     */
    public IncidentAnalysis analyzeSynchronously(String title) {
        IncidentContext context = collectDataInParallel(title);
        return claudeClient.analyze(context);
    }

    /**
     * Параллельный сбор данных из всех источников.
     *
     * Используем CompletableFuture + virtual thread executor.
     * Каждый клиент обрабатывает свои ошибки внутри и возвращает empty/fallback —
     * поэтому join() здесь безопасен.
     */
    private IncidentContext collectDataInParallel(String title) {
        var grafanaFuture = CompletableFuture.supplyAsync(
                grafanaClient::getMetricsSummary, taskExecutor);

        var sentryFuture = CompletableFuture.supplyAsync(
                sentryClient::getRecentIssues, taskExecutor);

        var lokiFuture = CompletableFuture.supplyAsync(
                lokiClient::getErrorPatterns, taskExecutor);

        var githubFuture = CompletableFuture.supplyAsync(
                gitHubClient::getRecentDeployments, taskExecutor);

        // Ждём все 4 задачи. Каждая уже защищена try/catch внутри клиента.
        CompletableFuture.allOf(grafanaFuture, sentryFuture, lokiFuture, githubFuture).join();

        return new IncidentContext(
                title,
                grafanaFuture.join(),
                sentryFuture.join(),
                lokiFuture.join(),
                githubFuture.join()
        );
    }
}
