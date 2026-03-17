package com.incident.commander.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.incident.commander.model.IncidentContext.MetricsSummary;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

/**
 * Читает текущие firing-алерты из Grafana Alertmanager API.
 * Дополнительно можно подключить Prometheus query_range для метрик.
 *
 * API: GET /api/alertmanager/grafana/api/v2/alerts?active=true&silenced=false
 */
@Slf4j
@Component
public class GrafanaClient {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public GrafanaClient(
            RestClient.Builder builder,
            ObjectMapper objectMapper,
            @Value("${app.grafana.url}") String grafanaUrl,
            @Value("${app.grafana.token}") String grafanaToken) {
        this.objectMapper = objectMapper;
        this.restClient = builder
                .baseUrl(grafanaUrl)
                .defaultHeader("Authorization", "Bearer " + grafanaToken)
                .defaultHeader("Content-Type", "application/json")
                .build();
    }

    public MetricsSummary getMetricsSummary() {
        try {
            String response = restClient.get()
                    .uri("/api/alertmanager/grafana/api/v2/alerts?active=true&silenced=false")
                    .retrieve()
                    .body(String.class);

            return parseAlerts(response);
        } catch (Exception e) {
            log.warn("Grafana unavailable: {}", e.getMessage());
            return MetricsSummary.unavailable();
        }
    }

    @SuppressWarnings("unchecked")
    private MetricsSummary parseAlerts(String json) {
        try {
            List<Map<String, Object>> alerts = objectMapper.readValue(json, List.class);

            List<String> firingAlerts = alerts.stream()
                    .map(alert -> {
                        var labels = (Map<String, String>) alert.getOrDefault("labels", Map.of());
                        var annotations = (Map<String, String>) alert.getOrDefault("annotations", Map.of());
                        return "[%s] %s".formatted(
                                labels.getOrDefault("severity", "unknown"),
                                annotations.getOrDefault("summary", labels.getOrDefault("alertname", "unknown"))
                        );
                    })
                    .toList();

            // Извлекаем ключевые метрики из labels/annotations если они там есть
            String errorRate = extractFromAlerts(alerts, "error_rate", "elevated (see alerts)");
            String latency = extractFromAlerts(alerts, "latency", "elevated (see alerts)");
            String cpu = extractFromAlerts(alerts, "cpu", "see Grafana");

            return new MetricsSummary(errorRate, latency, cpu, "see Grafana for exact time", firingAlerts);
        } catch (Exception e) {
            log.warn("Failed to parse Grafana response: {}", e.getMessage());
            return MetricsSummary.unavailable();
        }
    }

    @SuppressWarnings("unchecked")
    private String extractFromAlerts(List<Map<String, Object>> alerts, String keyword, String fallback) {
        return alerts.stream()
                .filter(a -> {
                    var labels = (Map<String, String>) a.getOrDefault("labels", Map.of());
                    var annotations = (Map<String, String>) a.getOrDefault("annotations", Map.of());
                    return labels.toString().toLowerCase().contains(keyword)
                            || annotations.toString().toLowerCase().contains(keyword);
                })
                .findFirst()
                .map(a -> {
                    var annotations = (Map<String, String>) a.getOrDefault("annotations", Map.of());
                    return annotations.getOrDefault("value", "elevated");
                })
                .orElse(fallback);
    }

    /**
     * Дополнительный метод для прямых Prometheus-запросов через Grafana proxy.
     * Используется если нужна конкретная метрика, а не просто alerts.
     *
     * datasourceId — ID datasource в Grafana (найти в Settings → Data Sources)
     * query        — PromQL, например: rate(http_requests_total{status=~"5.."}[5m])
     */
    public String queryPrometheus(int datasourceId, String query, String startRfc3339, String endRfc3339) {
        try {
            return restClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/api/datasources/proxy/{id}/api/v1/query_range")
                            .queryParam("query", query)
                            .queryParam("start", startRfc3339)
                            .queryParam("end", endRfc3339)
                            .queryParam("step", "60")
                            .build(datasourceId))
                    .retrieve()
                    .body(String.class);
        } catch (Exception e) {
            log.warn("Prometheus query failed: {}", e.getMessage());
            return "{}";
        }
    }
}
