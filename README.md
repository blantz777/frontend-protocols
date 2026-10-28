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
| `POST /v1/messages/count_tokens` | Anthropic | `AnthropicController` |
| `POST /v1/chat/completions` | OpenAI | `OpenAiController` |
| `POST /api/chat`, `GET /api/tags`, … | Ollama | `OllamaController` |
| `POST /v1beta/.../generateContent` | Gemini | `GeminiController` |
| `GET /v1/models` | header-selected | `SharedController` |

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

`SharedController` (`GET /v1/models`) registers whenever the Anthropic or OpenAI controller is
enabled (`@ConditionalOnExpression`). It returns the Anthropic catalogue (ids prefixed `claude-`)
when the request carries an `anthropic-version` or `x-api-key` header, otherwise the OpenAI
catalogue. To override it, exclude this class from component scanning and supply your own
controller — do **not** add `@ConditionalOnMissingBean`, which self-suppresses on a scanned bean.

## Build

```bash
./gradlew build                  # compile, spotless, test, PMD, JaCoCo
./gradlew publishToMavenLocal    # install to ~/.m2
```

The build enforces **LINE ≥ 0.95 AND BRANCH ≥ 0.95** covered ratio (`jacocoTestCoverageVerification`,
wired into `check`), plus Spotless (google-java-format) and PMD.

## Dependencies

- `compileOnly` Spring (context, web, webmvc, boot-autoconfigure), slf4j, jakarta servlet/annotation
  — provided by the consuming Spring Boot app; exposed to tests via `testImplementation.extendsFrom compileOnly`.
- `api` `jackson-databind` (appears in public signatures) and `com.lantz:mcpserver:1.6.0`
  (`DispatchService.getMcpTools()` returns `McpToolProvider`; services use `ToolDefinition`).

See [CLAUDE.md](CLAUDE.md) for the full source layout, testing approach, and rebuild workflow.

## Exploring the codebase

This project has an [Understand Anything](https://github.com/Egonex-AI/Understand-Anything)
knowledge graph checked into `.ua/`, mapping its architecture, layers, and a guided tour of the
source. To browse it, run:

```bash
npx https://github.com/Egonex-AI/Understand-Anything/releases/latest/download/understand-anything-viewer.tgz /path/to/frontend-protocols
```

This starts a local dashboard server and prints a one-time tokenized URL to open in your
browser (the token is generated fresh per run, so there's no fixed link to bookmark here).
