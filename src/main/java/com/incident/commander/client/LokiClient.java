package com.incident.commander.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.incident.commander.model.IncidentContext.LogPattern;
import com.incident.commander.service.LogDeduplicator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * Читает ERROR/CRITICAL логи из Grafana Loki за последние 30 минут.
 * Возвращает дедуплицированные паттерны (не сырые строки).
 *
 * API: GET /loki/api/v1/query_range
 *      ?query={app="my-app"} |= "ERROR"
 *      &start=<unix_nano>
 *      &end=<unix_nano>
 *      &limit=500
 *
 * Если используете Kibana/Elasticsearch — см. комментарий queryElasticsearch() ниже.
 */
@Slf4j
@Component
public class LokiClient {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final LogDeduplicator deduplicator;
    private final String appName;

    public LokiClient(
            RestClient.Builder builder,
            ObjectMapper objectMapper,
            LogDeduplicator deduplicator,
            @Value("${app.loki.url}") String lokiUrl,
            @Value("${app.loki.app-name}") String appName) {
        this.objectMapper = objectMapper;
        this.deduplicator = deduplicator;
        this.appName = appName;
        this.restClient = builder.baseUrl(lokiUrl).build();
    }

    public List<LogPattern> getErrorPatterns() {
        try {
            Instant end = Instant.now();
            Instant start = end.minus(30, ChronoUnit.MINUTES);

            // LogQL запрос: все ERROR и CRITICAL логи из нашего приложения
            String query = "{app=\"%s\"} |~ \"ERROR|CRITICAL|Exception|timeout\"".formatted(appName);

            String response = restClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/loki/api/v1/query_range")
                            .queryParam("query", query)
                            .queryParam("start", toNano(start))
                            .queryParam("end", toNano(end))
                            .queryParam("limit", "500")
                            .queryParam("direction", "backward")
                            .build())
                    .retrieve()
                    .body(String.class);

            return parseAndDeduplicate(response);
        } catch (Exception e) {
            log.warn("Loki unavailable: {}", e.getMessage());
            return List.of();
        }
    }

    private List<LogPattern> parseAndDeduplicate(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode results = root.path("data").path("result");

            List<String> rawLines = new ArrayList<>();

            for (JsonNode stream : results) {
                JsonNode values = stream.path("values");
                String service = stream.path("stream").path("app").asText(appName);

                for (JsonNode entry : values) {
                    // entry = ["<timestamp_nano>", "<log_line>"]
                    String line = entry.get(1).asText();
                    rawLines.add(line);
                }
            }

            return deduplicator.deduplicate(rawLines, appName);
        } catch (Exception e) {
            log.warn("Failed to parse Loki response: {}", e.getMessage());
            return List.of();
        }
    }

    private long toNano(Instant instant) {
        return instant.getEpochSecond() * 1_000_000_000L + instant.getNano();
    }
}
