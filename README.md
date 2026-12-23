# frontend-protocols

A reusable Spring Boot library providing the generic chat **wire-format protocol layer** — the
Anthropic, OpenAI, Ollama, and Gemini controllers and services — extracted from the Ai-router
project. Each protocol service decodes its client wire format into a `ChatRequest`, has a `ChatBackend`
supplied by the consuming application answer it, and encodes the answer's `ChatEvent`s back into
that wire format. The library makes no LLM calls and holds no routing or tool policy.

- **Artifact:** `net.blantz:frontend-protocols:3.3.2-SNAPSHOT`
- **Package root:** `net.blantz.protocol`
- **Java:** 27 (`java-library`)

## Endpoints (enabled per `wire.enable.{protocol}.controller` properties)

| Path | Format | Controller |
|---|---|---|
| `POST /v1/messages` | Anthropic | `AnthropicController` |
| `POST /v1/messages/count_tokens` | Anthropic | `AnthropicController` |
| `POST /v1/chat/completions` | OpenAI | `OpenAiController` |
| `POST /api/chat`, `GET /api/tags`, … | Ollama | `OllamaController` |
| `POST /v1beta/.../generateContent` | Gemini | `GeminiController` |
| `GET /v1/models` | header-selected | `SharedController` |

## The seam (implement in the consuming app)

One interface, `backend/ChatBackend`:

```java
void chat(ChatRequest request, ChatSink sink);   // blocking; the sink throws on client disconnect
List<ModelInfo> models();                        // GET /v1/models, GET /api/tags
String defaultModel();                           // the model named when a request names none
default Optional<JsonNode> passthrough(ChatRequest request);  // raw multimodal passthrough
```

The backend hands the sink `ChatEvent`s — `Text`, `Progress`, `ToolUse` (a client-executed tool,
e.g. Claude Code's `tool_use`), `Error`, `Done` — and the protocol writes each one in its format.
Failures follow one contract per protocol: before the response is committed, a
`@RestControllerAdvice` returns that protocol's error body; once a stream has started, the
protocol's stream writer emits its in-band error. In Ai-router, `ClusterService` implements
`ChatBackend`.

## Use it

In the `~/git/ai/cluster-build` composite the dependency resolves to this repo's source; a
standalone build resolves the snapshot from the `ai` organization's Maven registry on Forgejo
(`http://synology.blantz.net:3000/api/packages/ai/maven`, credentials `forgejoMavenUser` /
`forgejoMavenToken` in `~/.gradle/gradle.properties`; apps get the repository from build-logic's
`net.blantz.app-conventions`), or build it from source. CI publishes the snapshot after a passing push to
master. Add:

```groovy
implementation 'net.blantz:frontend-protocols:3.3.2-SNAPSHOT'
```

Include the package in component scanning (the controllers are `@RestController`s in
`net.blantz.protocol`):

```java
@SpringBootApplication(scanBasePackages = {"net.blantz.myapp", "net.blantz.protocol"})
```

`SharedController` (`GET /v1/models`) registers whenever the Anthropic or OpenAI controller is
enabled (`@ConditionalOnExpression`). It returns the Anthropic catalogue (ids prefixed `claude-`)
when the request carries an `anthropic-version` or `x-api-key` header, otherwise the OpenAI
catalogue. To override it, exclude this class from component scanning and supply your own
controller — do **not** add `@ConditionalOnMissingBean`, which self-suppresses on a scanned bean.

## Build

```bash
./gradlew build                  # compile, spotless, test, PMD, JaCoCo
./gradlew publishAllPublicationsToForgejoRepository   # publish the snapshot (CI does this on master)
```

Within the cluster workspace: `cd ~/git/ai/cluster-build && ./check-all.sh frontend-protocols`.

The build enforces **LINE ≥ 0.95 AND BRANCH ≥ 0.95** covered ratio (`jacocoTestCoverageVerification`,
wired into `check`), plus Spotless (google-java-format) and PMD.

## Dependencies

- `compileOnly` Spring (context, web, webmvc, boot-autoconfigure), slf4j, jakarta servlet/annotation
  — provided by the consuming Spring Boot app; exposed to tests via `testImplementation.extendsFrom compileOnly`.
- `api` `jackson-databind` (appears in public signatures). No other runtime dependency (3.0
  dropped `net.blantz:mcpserver`: tools are the backend's business).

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

## Licence

This library is licensed under the GNU Lesser General Public License, version 3 or later (LGPL-3.0-or-later). See [COPYING.LESSER](COPYING.LESSER), which adds to the GNU General Public License in [COPYING](COPYING).
