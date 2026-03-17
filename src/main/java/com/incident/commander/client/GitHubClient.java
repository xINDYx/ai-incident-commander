package com.incident.commander.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.incident.commander.model.IncidentContext.Deployment;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Читает последние production-деплои из GitHub Deployments API.
 * Для GitLab — используйте GitLab Deployments API (аналогичная структура).
 *
 * API: GET /repos/{owner}/{repo}/deployments?environment=production&per_page=5
 *      Authorization: Bearer {token}
 */
@Slf4j
@Component
public class GitHubClient {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String owner;
    private final String repo;

    public GitHubClient(
            RestClient.Builder builder,
            ObjectMapper objectMapper,
            @Value("${app.github.token}") String githubToken,
            @Value("${app.github.owner}") String owner,
            @Value("${app.github.repo}") String repo) {
        this.objectMapper = objectMapper;
        this.owner = owner;
        this.repo = repo;
        this.restClient = builder
                .baseUrl("https://api.github.com")
                .defaultHeader("Authorization", "Bearer " + githubToken)
                .defaultHeader("Accept", "application/vnd.github+json")
                .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
                .build();
    }

    public List<Deployment> getRecentDeployments() {
        try {
            String response = restClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/repos/{owner}/{repo}/deployments")
                            .queryParam("environment", "production")
                            .queryParam("per_page", "5")
                            .build(owner, repo))
                    .retrieve()
                    .body(String.class);

            return parseDeployments(response);
        } catch (Exception e) {
            log.warn("GitHub unavailable: {}", e.getMessage());
            return List.of();
        }
    }

    private List<Deployment> parseDeployments(String json) {
        try {
            DeploymentDto[] dtos = objectMapper.readValue(json, DeploymentDto[].class);
            return Arrays.stream(dtos)
                    .map(dto -> new Deployment(
                            repo,
                            dto.ref(),
                            dto.createdAt(),
                            extractLogin(dto.creator()),
                            extractDescription(dto.payload())
                    ))
                    .toList();
        } catch (Exception e) {
            log.warn("Failed to parse GitHub response: {}", e.getMessage());
            return List.of();
        }
    }

    private String extractLogin(Map<String, Object> creator) {
        if (creator == null) return "unknown";
        return String.valueOf(creator.getOrDefault("login", "unknown"));
    }

    private String extractDescription(Map<String, Object> payload) {
        if (payload == null || payload.isEmpty()) return "no description";
        return String.valueOf(payload.getOrDefault("description",
                payload.getOrDefault("version", "see commit")));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record DeploymentDto(
            @JsonProperty("ref") String ref,
            @JsonProperty("created_at") String createdAt,
            @JsonProperty("creator") Map<String, Object> creator,
            @JsonProperty("payload") Map<String, Object> payload
    ) {}
}
