package com.incident.commander.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.incident.commander.model.IncidentContext.SentryIssue;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Читает новые unresolved issues из Sentry за последние N минут.
 *
 * API: GET https://sentry.io/api/0/projects/{org}/{project}/issues/
 *       ?query=is:unresolved&sort=date&limit=20
 *       Authorization: Bearer {token}
 */
@Slf4j
@Component
public class SentryClient {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String organization;
    private final String project;

    public SentryClient(
            RestClient.Builder builder,
            ObjectMapper objectMapper,
            @Value("${app.sentry.url:https://sentry.io}") String sentryUrl,
            @Value("${app.sentry.token}") String sentryToken,
            @Value("${app.sentry.organization}") String organization,
            @Value("${app.sentry.project}") String project) {
        this.objectMapper = objectMapper;
        this.organization = organization;
        this.project = project;
        this.restClient = builder
                .baseUrl(sentryUrl)
                .defaultHeader("Authorization", "Bearer " + sentryToken)
                .build();
    }

    public List<SentryIssue> getRecentIssues() {
        try {
            String since = Instant.now().minus(30, ChronoUnit.MINUTES).toString();

            String response = restClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/api/0/projects/{org}/{project}/issues/")
                            .queryParam("query", "is:unresolved")
                            .queryParam("sort", "date")
                            .queryParam("limit", "20")
                            .queryParam("start", since)
                            .build(organization, project))
                    .retrieve()
                    .body(String.class);

            return parseIssues(response);
        } catch (Exception e) {
            log.warn("Sentry unavailable: {}", e.getMessage());
            return List.of();
        }
    }

    private List<SentryIssue> parseIssues(String json) {
        try {
            SentryIssueDto[] dtos = objectMapper.readValue(json, SentryIssueDto[].class);
            return Arrays.stream(dtos)
                    .map(dto -> new SentryIssue(
                            dto.title(),
                            dto.firstSeen(),
                            parseCount(dto.count()),
                            dto.culprit(),
                            extractTopFrame(dto.metadata())
                    ))
                    .toList();
        } catch (Exception e) {
            log.warn("Failed to parse Sentry response: {}", e.getMessage());
            return List.of();
        }
    }

    private int parseCount(String count) {
        try {
            return Integer.parseInt(count.replace(",", "").replace("k", "000"));
        } catch (Exception e) {
            return 0;
        }
    }

    @SuppressWarnings("unchecked")
    private String extractTopFrame(Map<String, Object> metadata) {
        if (metadata == null) return "N/A";
        return String.valueOf(metadata.getOrDefault("filename",
                metadata.getOrDefault("function", "N/A")));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record SentryIssueDto(
            @JsonProperty("title") String title,
            @JsonProperty("firstSeen") String firstSeen,
            @JsonProperty("count") String count,
            @JsonProperty("culprit") String culprit,
            @JsonProperty("metadata") Map<String, Object> metadata
    ) {}
}
