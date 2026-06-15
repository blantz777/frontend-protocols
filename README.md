# frontend-protocols

A reusable Spring Boot library providing the generic chat **wire-format protocol layer** — the
Anthropic, OpenAI, Ollama, and Gemini controllers and services — extracted from the Ai-router
project. Each protocol controller translates its client wire format to/from a common shape and
routes prompts through a `DispatchService` implementation supplied by the consuming application.

- **Artifact:** `com.lantz:frontend-protocols:1.0.0`
- **Package root:** `com.lantz.protocol`
- **Java:** 21 (`java-library`)

## Endpoints (enabled per `wire.enable.{protocol}.controller` properties)

| Path | Format | Controller |
|---|---|---|
| `POST /v1/messages` | Anthropic | `AnthropicController` |
| `POST /v1/chat/completions` | OpenAI | `OpenAiController` |
| `POST /api/chat`, `GET /api/tags`, … | Ollama | `OllamaController` |
| `POST /v1beta/.../generateContent` | Gemini | `GeminiController` |
| `GET /v1/models` | header-selected | `SharedController` (overridable) |

## The two seams (implement in the consuming app)

| Interface | Purpose |
|---|---|
| `interfaces/DispatchService` | Route a prompt → agent; resolve specialist categories; expose the MCP tool provider |
| `interfaces/LocalConfig` | Deployment-specific config: model catalogue, prompt messages |

The protocol beans depend only on these interfaces, so the library carries no deployment-specific
code. In Ai-router, `ClusterService` implements `DispatchService` and `ClusterConfig` implements
`LocalConfig`.

## Use it

`mavenLocal()` plus:

```groovy
implementation 'com.lantz:frontend-protocols:1.0.0'
```

Include the package in component scanning (the controllers are `@RestController`s in
`com.lantz.protocol`):

```java
@SpringBootApplication(scanBasePackages = {"com.lantz.myapp", "com.lantz.protocol"})
```

`SharedController` is registered with `@ConditionalOnMissingBean`, so a consumer can supply its own
bean to override it.

## Build

```bash
./gradlew build                  # compile, spotless, test, PMD, JaCoCo
./gradlew publishToMavenLocal    # install to ~/.m2
```

The build enforces **LINE ≥ 0.95 AND BRANCH ≥ 0.95** instruction coverage (`jacocoTestCoverageVerification`,
wired into `check`), plus Spotless (google-java-format) and PMD.

## Dependencies

- `compileOnly` Spring (context, web, webmvc, boot-autoconfigure), slf4j, jakarta servlet/annotation
  — provided by the consuming Spring Boot app; exposed to tests via `testImplementation.extendsFrom compileOnly`.
- `api` `jackson-databind` (appears in public signatures) and `com.lantz:mcpserver:1.6.0`
  (`DispatchService.getMcpTools()` returns `McpToolProvider`; services use `ToolDefinition`).

See [CLAUDE.md](CLAUDE.md) for the full source layout, testing approach, and rebuild workflow.
