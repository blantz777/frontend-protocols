# frontend-protocols — Wire-Format Protocol Library

Reusable Spring Boot library providing the generic chat wire-format layer (Anthropic, OpenAI,
Ollama, Gemini) extracted from the Ai-router project. Controllers and services translate each
client wire format to/from a common shape and route prompts through a `DispatchService`
implementation supplied by the consuming application.

Artifact coordinates: **`com.lantz:frontend-protocols:1.0.0`** · package root: `com.lantz.protocol`

## Build & publish

```bash
./gradlew build                  # compile, spotless, test, PMD, JaCoCo (≥ 95% enforced)
./gradlew publishToMavenLocal    # install com.lantz:frontend-protocols:1.0.0 to ~/.m2
```

JaCoCo enforces **LINE ≥ 0.95 AND BRANCH ≥ 0.95** (`check.dependsOn
jacocoTestCoverageVerification`). Javadoc is expanded to `javadoc/` after every build.

## Dependencies

- **Java 21**, library conventions (`java-library`).
- **`compileOnly` Spring** (context, web, webmvc, boot-autoconfigure), slf4j, jakarta servlet/
  annotation — provided at runtime by the consuming Spring Boot app. Exposed to the test
  classpath via `testImplementation.extendsFrom compileOnly`.
- **`api` jackson-databind** — `JsonNode`/`ObjectNode`/`ArrayNode` appear in public signatures.
- **`api` com.lantz:mcpserver:1.6.0** — `DispatchService.getMcpTools()` returns `McpToolProvider`;
  services use `ToolDefinition`. Published via `mcpserver`'s own `publishToMavenLocal`.

## The two seams (implement these in the consuming app)

| Interface | Purpose | Ai-router implementation |
|---|---|---|
| `interfaces/DispatchService` | Route a prompt → agent; resolve specialist categories; expose the MCP tool provider | `ClusterService` |
| `interfaces/LocalConfig` | Deployment-specific config: model catalogue, prompt messages | `ClusterConfig` |

Both are annotated `@ConditionalOnMissingClass` and the protocol beans depend only on the
interfaces, so the library carries no cluster-specific code.

## Wiring into a consuming app

The protocol classes are `@RestController`/`@Service`/`@Component` in `com.lantz.protocol.*`.
The consumer must include that package in component scanning:

```java
@SpringBootApplication(scanBasePackages = {"com.lantz.myapp", "com.lantz.protocol"})
```

Controllers are gated by `wire.enable.{anthropic,openai,gemini}.controller` properties.
`SharedController` (`GET /v1/models`) registers whenever a wire protocol is enabled
(`@ConditionalOnExpression` on `wire.enable.anthropic.controller || wire.enable.openai.controller`).
It picks the Anthropic catalogue (ids prefixed `claude-`) when the request carries an
`anthropic-version` **or** `x-api-key` header, otherwise the OpenAI catalogue. Do NOT add
`@ConditionalOnMissingBean` here — on a component-scanned bean it evaluates against itself and
permanently suppresses registration (which broke `GET /v1/models`). A consumer that wants to
override it should exclude this class from its component scan and supply its own controller.

## Source layout

```
src/main/java/com/lantz/protocol/
├── SharedController.java        GET /v1/models (format chosen by header)
├── interfaces/
│   ├── DispatchService.java     routing + MCP seam → consumer implements
│   ├── LocalConfig.java         deployment config seam → consumer implements
│   └── ProgressContext.java     thread-local sink for streaming tool progress
├── utils/
│   ├── FormatAdapter.java       Anthropic ↔ OpenAI ↔ Ollama ↔ Gemini translation
│   ├── ProtocolUtils.java       Ollama streaming + MCP tool arg/result helpers
│   └── SessionIdExtractor.java  per-client session ID strategy
├── anthropic/  AnthropicController, AnthropicService, AnthropicUtils   POST /v1/messages, /v1/messages/count_tokens
├── openai/     OpenAiController, OpenAiService                         POST /v1/chat/completions
├── ollama/     OllamaController, OllamaService                        POST /api/chat, /api/tags…
└── gemini/     GeminiController, GeminiService, GeminiAdapter, Gemini{Request,Response}
```

## Testing approach

Plain JUnit 5 + Mockito unit tests (no Spring context). Each class under test is instantiated
directly with mocked collaborators; streaming is verified by capturing `ChunkHandler`/
`SseEmitter` output. Tests mirror this style under `src/test/java/com/lantz/protocol/`.

Note: `OllamaService`'s constructor takes two `DispatchService` routing params (the same bean in
production); pass the same mock for both.

## Rebuilding after changes

This library is a dependency of **Ai-router** (`com.lantz:frontend-protocols:1.0.0`). Republish
before rebuilding Ai-router:

```bash
cd ~/git/frontend-protocols && ./gradlew publishToMavenLocal
cd ~/git/Ai-router && ./gradlew bootJar
```
