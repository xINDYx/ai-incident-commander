package com.incident.commander.model;

import java.util.List;

/**
 * Агрегированный контекст инцидента — результат параллельного сбора данных
 * из всех источников (Grafana, Sentry, Loki, GitHub).
 */
public record IncidentContext(
        String title,
        MetricsSummary metrics,
        List<SentryIssue> sentryIssues,
        List<LogPattern> logPatterns,
        List<Deployment> deployments
) {

    public record MetricsSummary(
            String errorRate,
            String latencyP99,
            String cpuPeak,
            String anomalyStartTime,
            List<String> firingAlerts
    ) {
        public static MetricsSummary unavailable() {
            return new MetricsSummary("N/A", "N/A", "N/A", "N/A", List.of("Grafana unavailable"));
        }
    }

    public record SentryIssue(
            String title,
            String firstSeen,
            int eventCount,
            String culprit,
            String topStackFrame
    ) {}

    /**
     * Дедуплицированный паттерн лог-строки.
     * Вместо 847 одинаковых строк — один паттерн с count=847.
     */
    public record LogPattern(
            String pattern,
            int count,
            String level,
            String service
    ) {}

    public record Deployment(
            String service,
            String version,
            String deployedAt,
            String author,
            String changeDescription
    ) {}
}
