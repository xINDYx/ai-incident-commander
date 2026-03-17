package com.incident.commander.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Результат анализа инцидента от LLM.
 * Десериализуется напрямую из JSON-ответа Claude.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record IncidentAnalysis(
        @JsonProperty("impact") String impact,
        @JsonProperty("timeline") List<TimelineEvent> timeline,
        @JsonProperty("hypotheses") List<Hypothesis> hypotheses,
        @JsonProperty("immediateActions") List<String> immediateActions
) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TimelineEvent(
            @JsonProperty("time") String time,
            @JsonProperty("event") String event
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Hypothesis(
            @JsonProperty("description") String description,
            @JsonProperty("confidence") double confidence,
            @JsonProperty("evidence") List<String> evidence,
            @JsonProperty("action") String action
    ) {}

    public static IncidentAnalysis fallback() {
        return new IncidentAnalysis(
                "LLM analysis failed — check logs manually",
                List.of(),
                List.of(),
                List.of("Open Grafana", "Check Sentry", "Review recent deployments")
        );
    }
}
