package com.incident.commander.service;

import com.incident.commander.model.IncidentContext.LogPattern;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Превращает тысячи сырых лог-строк в небольшой список уникальных паттернов.
 *
 * Например, 847 строк вида:
 *   "2026-03-17 03:13:45 ERROR Connection pool exhausted, waiting..."
 *   "2026-03-17 03:13:46 ERROR Connection pool exhausted, waiting..."
 * → один паттерн: "Connection pool exhausted, waiting..." (count=847)
 *
 * Это критично для LLM — мы не хотим отправлять 847 одинаковых токенов.
 */
@Service
public class LogDeduplicator {

    // Удаляем из строки: timestamp, thread name, UUID, IP, числа — остаётся смысловая часть
    private static final Pattern NOISE_PATTERN = Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}[.,]?\\d*Z?|" + // timestamps
            "\\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\b|" + // UUIDs
            "\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b|" +  // IP addresses
            "\\bthread-\\d+\\b|\\[.*?\\]|" +          // thread names, brackets
            "\\b\\d{5,}\\b"                            // long numbers (IDs, ports)
    );

    private static final int MAX_PATTERNS = 15;

    /**
     * @param rawLines  сырые лог-строки из Loki/Kibana
     * @param service   имя сервиса (для поля LogPattern.service)
     * @return  топ MAX_PATTERNS паттернов, отсортированных по count DESC
     */
    public List<LogPattern> deduplicate(List<String> rawLines, String service) {
        Map<String, PatternAccumulator> buckets = new LinkedHashMap<>();

        for (String line : rawLines) {
            String level = extractLevel(line);
            String normalized = normalize(line);

            // Берём первые 120 символов нормализованной строки как ключ паттерна
            String key = normalized.length() > 120 ? normalized.substring(0, 120) : normalized;

            buckets.computeIfAbsent(key, k -> new PatternAccumulator(k, level))
                   .increment();
        }

        return buckets.values().stream()
                .sorted(Comparator.comparingInt(PatternAccumulator::count).reversed())
                .limit(MAX_PATTERNS)
                .map(acc -> new LogPattern(acc.pattern(), acc.count(), acc.level(), service))
                .toList();
    }

    private String normalize(String line) {
        return NOISE_PATTERN.matcher(line).replaceAll("").trim();
    }

    private String extractLevel(String line) {
        String upper = line.toUpperCase();
        if (upper.contains("CRITICAL") || upper.contains("FATAL")) return "CRITICAL";
        if (upper.contains("ERROR")) return "ERROR";
        if (upper.contains("WARN")) return "WARN";
        return "INFO";
    }

    private static final class PatternAccumulator {
        private final String pattern;
        private final String level;
        private int count = 0;

        PatternAccumulator(String pattern, String level) {
            this.pattern = pattern;
            this.level = level;
        }

        void increment() { count++; }
        int count() { return count; }
        String pattern() { return pattern; }
        String level() { return level; }
    }
}
