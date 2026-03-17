# AI Incident Commander

> Находит причину падения прода за 2 минуты вместо 40.

AI-агент для SRE-команд. При инциденте параллельно читает данные из Grafana, Sentry, Loki и GitHub,
отправляет агрегированный контекст в Claude API и постит готовый анализ (timeline, root cause, действия) в Slack.

---

## Как это работает

```
/incident start "API latency spike"
         │
         ▼ (немедленно, <1 сек)
  ✅ Анализирую инцидент... (~60-90 сек)
         │
         ▼ (параллельно, virtual threads)
  ┌──────┬──────┬──────┬──────┐
  Grafana Sentry  Loki  GitHub
  └──────┴──────┴──────┴──────┘
         │
         ▼ (фильтрация + дедупликация)
   ~5KB контекста вместо ~5MB сырых логов
         │
         ▼
   Claude Sonnet API (~60 сек)
         │
         ▼ (в Slack)
  🔴 Инцидент #1001 | API latency spike
  📊 ВЛИЯНИЕ: Оформление заказов недоступно...
  🕐 TIMELINE: 03:09 деплой → 03:12 CPU spike...
  🎯 [78%] N+1 запросы в payments-service v2.4.1
     → kubectl rollout undo deployment/payments-service
```

---

## Требования

- Java 25+ (проект собирается с target 25, runtime 25)
- Maven 3.9+
- Docker + Docker Compose
- Аккаунты: Anthropic API, Grafana, Sentry, GitHub, Slack

---

## Быстрый старт

### 1. Клонировать и настроить окружение

```bash
git clone <repo-url>
cd ai-incident-commander

cp .env.example .env
# Открыть .env и заполнить все ключи
```

### 2. Запустить через Docker Compose

```bash
docker compose up --build
```

Сервис будет доступен на `http://localhost:8080`.

### 3. Проверить без Slack (через curl)

```bash
curl -X POST http://localhost:8080/api/incidents/analyze \
  -H "Content-Type: application/json" \
  -d '{"title": "API latency spike in payments-service"}'
```

Ответ придёт через ~60-90 секунд (время ответа Claude).

### 4. Подключить Slack

1. Создайте Slack App: https://api.slack.com/apps
2. Включите **Incoming Webhooks**, скопируйте URL в `.env` → `SLACK_WEBHOOK_URL`
3. Добавьте **Slash Command** `/incident`:
   - Request URL: `https://your-host/api/incidents/slack/command`
   - Method: POST
4. Если приложение за NAT — используйте [ngrok](https://ngrok.com/) для туннеля:
   ```bash
   ngrok http 8080
   # Скопируйте https://xxxx.ngrok.io в Slack Slash Command URL
   ```

---

## Структура проекта

```
src/main/java/com/incident/commander/
├── IncidentCommanderApplication.java   # точка входа
├── config/
│   └── AppConfig.java                  # virtual thread executor, RestClient bean
├── controller/
│   └── IncidentController.java         # POST /slack/command, POST /analyze
├── service/
│   ├── IncidentOrchestrator.java       # главная логика: сбор → LLM → Slack
│   └── LogDeduplicator.java            # 50 000 строк → 15 паттернов
├── client/
│   ├── GrafanaClient.java              # читает firing alerts
│   ├── SentryClient.java               # читает новые issues
│   ├── LokiClient.java                 # читает ERROR-логи
│   ├── GitHubClient.java               # читает деплои
│   ├── ClaudeClient.java               # отправляет в LLM, парсит JSON
│   └── SlackClient.java                # форматирует и постит в Slack
└── model/
    ├── IncidentContext.java             # агрегированные данные (records)
    └── IncidentAnalysis.java           # ответ LLM (records + Jackson)

src/main/resources/
├── application.yml
└── prompts/
    └── incident-analysis.txt           # промпт для Claude (подставляем данные)
```

---

## Конфигурация источников

### Grafana
Используется [Alertmanager API](https://grafana.com/docs/grafana/latest/developers/http_api/alerting_notification_policies/).
Сервис читает текущие активные алерты.

Для метрик (Prometheus) раскомментируйте `GrafanaClient.queryPrometheus()` и настройте `datasourceId`.

### Sentry
Читаются `unresolved` issues за последние 30 минут.
Требуется token с правами `project:read`, `event:read`.

### Loki
LogQL запрос: `{app="APP_NAME"} |~ "ERROR|CRITICAL|Exception|timeout"`

Если используете **Kibana/Elasticsearch** — раскомментируйте метод `getErrorPatternsFromElasticsearch()`
в `LokiClient.java` и адаптируйте запрос к вашей схеме индексов.

### GitHub
Читаются последние 5 деплоев в окружение `production`.
Для GitLab используйте [GitLab Deployments API](https://docs.gitlab.com/ee/api/deployments.html) —
структура аналогична.

---

## Локальная LLM (без Claude API)

Если данные нельзя отправлять во внешние сервисы — замените Claude на Ollama:

```bash
# Установить Ollama
curl -fsSL https://ollama.com/install.sh | sh
ollama pull qwen2.5:32b

# Запустить сервер
OLLAMA_HOST=0.0.0.0:11434 ollama serve
```

В `ClaudeClient.java` измените:

```java
// Было
.baseUrl("https://api.anthropic.com")
// ...тело запроса в формате Anthropic

// Стало — Ollama совместим с OpenAI API
.baseUrl("http://ollama-host:11434")
```

И замените формат запроса на OpenAI-совместимый (`/v1/chat/completions`).

---

## Мониторинг самого агента

```bash
# Health check
curl http://localhost:8080/api/incidents/health

# Логи контейнера
docker compose logs -f incident-commander
```

---

## FAQ

**Q: Slack говорит "This app failed to respond" ?**
A: Контроллер должен ответить HTTP 200 за 3 секунды. `slackClient.sendAck()` вызывается
ДО запуска `analyzeAsync()`. Если проблема остаётся — проверьте что приложение стартовало успешно.

**Q: Claude долго отвечает ?**
A: Нормально — 30-90 секунд на анализ. Пользователь уже получил ACK ("Анализирую...").
Финальный ответ придёт через `response_url` когда будет готов.

**Q: Как добавить новый источник данных ?**
A: 1) Создайте `XxxClient.java` в пакете `client/`; 2) Инжектируйте в `IncidentOrchestrator`;
3) Добавьте в `collectDataInParallel()`; 4) Добавьте поле в `IncidentContext`; 5) Обновите промпт.

**Q: Логи содержат персональные данные (email, токены) ?**
A: Добавьте маскирование в `LogDeduplicator.normalize()` перед дедупликацией.
Паттерн для email: `[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}` → `[MASKED_EMAIL]`
