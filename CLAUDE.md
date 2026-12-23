# frontend-protocols — Wire-Format Protocol Library

Reusable Spring Boot library providing the generic chat wire-format layer (Anthropic, OpenAI,
Ollama, Gemini) extracted from the Ai-router project. Each protocol service decodes its wire
format into a `ChatRequest`, calls the consuming application's `ChatBackend`, and encodes the
`ChatEvent`s it gets back. The library makes **no LLM calls** and holds **no routing or tool
policy** (both moved into Ai-router in 3.0).

Artifact coordinates: **`net.blantz:frontend-protocols:3.3.2-SNAPSHOT`** · package root: `net.blantz.protocol`

## Build & publish

```bash
./gradlew build                  # compile, spotless, test, PMD, JaCoCo (≥ 95% enforced)
./gradlew publishAllPublicationsToForgejoRepository   # publish the snapshot by hand (CI does it on master)
```

In the cluster use the composite build: `cd ~/git/ai/cluster-build && ./check-all.sh
frontend-protocols` (this library + Ai-router, from source).

JaCoCo enforces **LINE ≥ 0.95 AND BRANCH ≥ 0.95** (`check.dependsOn
jacocoTestCoverageVerification`). Javadoc is expanded to `javadoc/` after every build.

PIT mutation score (`./gradlew pitest`, STRONGER): **99.0%** (1,046/1,057, 2026-12-02). The 11
survivors are equivalent or unobservable (keepalive-ticker cancellation, the tool-id map's expiry
sweep, nanosecond boundaries, `""` vs `null` for a session id that is then blank-checked).

## Dependencies

- **Java 27**, library conventions (`java-library`).
- **`compileOnly` Spring** (context, web, webmvc, boot-autoconfigure), slf4j, jakarta servlet/
  annotation — provided at runtime by the consuming Spring Boot app. Exposed to the test
  classpath via `testImplementation.extendsFrom compileOnly`. Compiled against Spring Boot 4.2.0 /
  Spring Framework 7.1.0 and servlet-api 6.1.0 (Tomcat 11). Its consumer (Ai-router) is on Boot 4,
  so Servlet 6.1 API is fine (`GeminiService` sets `StandardCharsets.UTF_8`); on Tomcat 10.1 it
  would fail at runtime (Ai-router#3).
- **Jackson 2 in Spring MVC** — the controllers bind `@RequestBody JsonNode` and return
  `ResponseEntity<ObjectNode>` (Jackson 2), and `GeminiService` injects a Jackson 2 `ObjectMapper`
  bean. On Boot 4 the consuming app needs `spring-boot-jackson2` and
  `spring.http.converters.preferred-json-mapper=jackson2` (build-logic README, "Spring Boot 4 and
  Jackson"); otherwise MVC uses Jackson 3 and there is no Jackson 2 `ObjectMapper` bean.
- **`api` jackson-databind** — `JsonNode`/`ObjectNode`/`ArrayNode` appear in public signatures.
- No other runtime dependency. 3.0 dropped `net.blantz:mcpserver` (tools are the backend's).

## The seam: `backend/ChatBackend` (implement it in the consuming app)

```java
void chat(ChatRequest request, ChatSink sink);              // blocking
List<ModelInfo> models();                                   // /v1/models, /api/tags
String defaultModel();                                      // model named when a request names none
default Optional<JsonNode> passthrough(ChatRequest request); // raw multimodal (OpenAI only asks)
```

- **`ChatRequest`** (record + builder): `protocol`, `model` (Claude Code's `claude-` picker prefix
  removed), `sessionId`, `prompt` (Claude Code meta-content stripped), `images`, `history`
  (`List<ChatTurn>`) + `historyAuthoritative` (the client resent the whole conversation — OpenAI,
  Ollama; Anthropic and Gemini send none), `stream`, `rawBody`, `flags` (`STRUCTURED_OUTPUT` — Anthropic `output_config.format`, not `output_config.effort`,
  `CLIENT_TOOLS` — streaming Claude Code runs tools itself, `AUXILIARY` — Gemini CLI scorer, and (3.3.1) Claude Code's background jobs: an Anthropic request that is unstreamed, has a `system` prompt and offers no tools, such as the progress summary that starts "Current state: …"),
  `slashTool`, `toolResult` (`ToolResult(toolName, text, question)` for a `tool_result` follow-up),
  and for native tool calling `tools` (`ToolSpec(name, description, inputSchema)`) + `messages`
  (`Message`: role SYSTEM/USER/ASSISTANT/TOOL, text, images, `ToolCall`s, tool-call id/name — the
  client's full conversation), filled only when the client offers tools (`hasClientTools()`).
- **`ChatEvent`** (sealed): `Text`, `Progress`, `ToolUse(name, input)` (the router's synthetic
  keyword tool call), `ToolCalls(calls, outputTokens, inputTokens)` (the model's native calls of the
  client's own tools), `Error(message)`, `Done(outputTokens, inputTokens)` (optional; returning ends
  the answer too). `inputTokens` (3.3, nullable; the two-argument / one-argument constructors leave
  it out) is the prompt's size as the model counted it; Anthropic streams send it as
  `message_delta.usage.input_tokens`, which Claude Code compares against its window to compact.
- **`ChatSink.accept`** blocks while the event is written and throws
  `ClientDisconnectedException` when the client is gone — the backend lets it propagate so
  generation stops.

### Native tool calling (3.1)

`tools/ClientToolCodec` decodes the tools a client offers and its full conversation from Anthropic
(`tools[].input_schema`, `tool_use`/`tool_result` blocks; Anthropic server tools without a schema
are skipped), OpenAI (`tools[].function`, assistant `tool_calls` with string arguments, `tool`
role) and Ollama (`tools[].function`, object arguments, `tool_name`), and encodes `ToolCall`s back:
Anthropic `tool_use` blocks with new `toolu_` ids and `stop_reason: tool_use`; OpenAI `tool_calls`
(streamed as one delta, then `finish_reason: tool_calls`); Ollama `message.tool_calls` then the
done line. Non-streamed bodies come from `FormatAdapter.wrapAnthropic/wrapOpenAi(text, model,
calls)` and `Streams.Reply.toolCalls()`. A request without tools is decoded exactly as before.
Golden transcripts: `golden/native-tools/*`.

Ai-router's `ClusterService` implements it. Every protocol service is decode → `backend.chat` →
encode, with one streaming encoder per format (`stream/EventWriter` subclasses:
`OpenAiSseWriter`, `AnthropicSseWriter`, `NdjsonWriter`; Gemini writes one SSE event) and
`Streams.sse` / `Streams.ndjson` / `Streams.collect` to run them.

**Non-streamed usage.** `Streams.collect` keeps the final `Done`/`ToolCalls` event's
`outputTokens` and `inputTokens` in `Streams.Reply`. The non-streamed replies report them:
- OpenAI `usage.prompt_tokens`, `completion_tokens` and `total_tokens`;
- Anthropic `usage.input_tokens` and `output_tokens`;
- Ollama `prompt_eval_count` and `eval_count`, left out when unknown.

A count the backend doesn't send is 0, as before.

**SSE keepalive.** `Streams.sse` ticks every `KEEPALIVE_MS / 3`; once a response has been silent for
`Streams.KEEPALIVE_MS` (15 s) the writer sends its keepalive (`EventWriter.keepAlive` →
`writeKeepAlive`): Anthropic `event: ping`, OpenAI chat and completions an SSE comment
(`:keepalive`); NDJSON (`Streams.ndjson`, since 2026-11-25) a `"done": false` line with empty
content (`message.content` or `response`), which Ollama sends itself and its clients show nothing
for (a blank line would break the Ollama CLI's parser). A model reading a long prompt can stay silent for minutes, and
Claude Code abandons a silent stream after about three minutes (then resends it unstreamed). Writes
share one lock (`ReentrantLock`, not `synchronized`: the writers run on virtual threads), so a
keepalive never lands inside another event, and none is sent before the opening or after the end.

**A keepalive that fails means the client is gone** (Ai-router#19, 2026-11-22). While the backend
is silent (waiting in a node's queue, or reading a long prompt) no event is written, so nothing else
would notice. `EventWriter.keepAlive` then marks the writer gone (`clientGone()`) and interrupts the
thread running the call: a request waiting in the router's node gate leaves the line, and a blocking
HTTP call is cancelled. When the call runs on its own thread (`EarlyStart`, Anthropic streams), the
writer's interrupted wait cancels the call's thread too. The interrupted call's failure is not
written to the client (it's gone), and the interrupt is cleared when the call ends. Non-streamed
responses have no keepalive (nothing can be written before the status is chosen), so they still
only notice at their next write, bounded by the router's 30-minute limit.

### Completions and embeddings (3.2)

Two optional SPIs beside `ChatBackend`, injected as `Optional<…>` (no bean → the endpoints answer
404 in the protocol's error shape):

```java
CompletionBackend: void complete(CompletionRequest request, ChatSink sink);   // Text…, Done
EmbeddingBackend:  Embeddings embed(String model, List<String> inputs);        // one vector each
```

- `CompletionRequest(protocol, model, prompt, suffix, maxTokens, temperature, stop, stream, raw)`
  — `suffix` non-null means fill-in-the-middle; `raw` means the client formatted the prompt itself.
- OpenAI `POST /v1/completions` (`openai/OpenAiCompletionsController` + `…Service`): `prompt` a
  string or array (first string), `suffix`, `max_tokens`, `temperature`, `stop` string or array;
  streamed as `text_completion` chunks (`OpenAiCompletionSseWriter`) ending with `finish_reason`
  `length` when the backend's token count reached `max_tokens`, else `stop`, then `[DONE]`.
- OpenAI `POST /v1/embeddings`: `input` a string or array of strings (token arrays → 400),
  `encoding_format` `float` or `base64` (little-endian float32 — the OpenAI SDKs' default).
- Ollama `/api/generate` with a `suffix` or `raw: true` goes to the `CompletionBackend` when there
  is one (options `num_predict`/`temperature`/`stop`), else to the `ChatBackend` as before;
  `/api/embed` (`input`) and the older `/api/embeddings` (`prompt`) call the `EmbeddingBackend`.
- `stream/BackendCall` (`sink -> …`) lets `EventWriter.run`, `Streams.sse/ndjson/collect` drive
  any backend call, so completions reuse the chat writers' end-exactly-once contract.
- A `ResponseStatusException`'s reason is the error message (`ProtocolErrorAdvice`).
- Goldens: `CompletionsGoldenTest` (`golden/openai/completions-*`, `embeddings-*`,
  `golden/ollama/generate-fim-*`, `generate-raw-*`, `embed*`).

### Error contract

`error/ProtocolErrorAdvice` (a `ResponseEntityExceptionHandler`) has one subclass per protocol,
scoped to its controller and gated by the same `wire.enable.*` property: Spring MVC's own
exceptions keep their 4xx, anything else is 500, the body is the protocol's error shape
(OpenAI `{"error":{message,type,param,code}}`, Anthropic `{"type":"error","error":{type,message}}`,
Ollama `{"error":"…"}`, Gemini `{"error":{code,message,status}}`). A committed response is left
alone: once a stream has started, its writer emits the same shape in-band (OpenAI error chunk +
`[DONE]`, Anthropic `event: error`, Ollama `{"error":…}` line).

**Prompt too long (3.3).** `backend/PromptTooLongException(promptTokens, maxTokens)` (a
`ChatException`) carries Anthropic's wording, `prompt is too long: N tokens > M maximum`, and is a
400 in every protocol's advice (Anthropic `invalid_request_error`). Claude Code compacts and retries
only on that HTTP 400; an in-band `error` event it just retries as is. So a streamed Anthropic
request starts the backend first (`Streams.start` → `stream/EarlyStart`, events held) and waits up
to `wire.anthropic.early-error-ms` (default 1000) for an immediate failure: a
`PromptTooLongException` in that time is thrown from the controller (→ 400); otherwise the SSE
stream opens and `EarlyStart.attached()` replays the held events and forwards the rest. The wait
delays only the first bytes; the backend works meanwhile. After the stream has started, the in-band
error uses type `invalid_request_error` for this message.

### What stays here, and why

Wire-level duplicate handling for Claude Code's parallel requests stays in `AnthropicService`:
both `tool_use` answers must carry the same id (replayed for 30 s per session + tool), and a
repeated `tool_result` id gets an empty message — both are about ids only the wire format has.
Coalescing duplicate *specialist* requests is routing (it depends on the route and protects the
router's memory) and lives in Ai-router's `SpecialistCoalescer`.

## Wiring into a consuming app

The protocol classes are `@RestController`/`@Service`/`@Component` in `net.blantz.protocol.*`.
The consumer must include that package in component scanning:

```java
@SpringBootApplication(scanBasePackages = {"net.blantz.myapp", "net.blantz.protocol"})
```

Controllers (and their error advice) are gated by
`wire.enable.{anthropic,openai,ollama,gemini}.controller` properties. `wire.stream.timeout-ms`
(default 600 000) bounds an SSE stream.
`SharedController` (`GET /v1/models`) registers whenever a wire protocol is enabled
(`@ConditionalOnExpression` on `wire.enable.anthropic.controller || wire.enable.openai.controller`).
It picks the Anthropic catalogue (ids prefixed `claude-`) when the request carries an
`anthropic-version` **or** `x-api-key` header, otherwise the OpenAI catalogue. Do NOT add
`@ConditionalOnMissingBean` here — on a component-scanned bean it evaluates against itself and
permanently suppresses registration (which broke `GET /v1/models`). A consumer that wants to
override it should exclude this class from its component scan and supply its own controller.

## Source layout

```
src/main/java/net/blantz/protocol/
├── SharedController.java        GET /v1/models (format chosen by header)
├── backend/                     THE seam: ChatBackend, ChatRequest, ChatTurn, ChatEvent, ChatSink,
│                                ModelInfo, Protocol, ChatException, PromptTooLongException, ClientDisconnectedException,
│                                ToolSpec/ToolCall/Message (native tools), CompletionBackend/
│                                CompletionRequest, EmbeddingBackend/Embeddings (3.2)
├── stream/                      EventWriter (per-format encoder base), Streams (SSE/NDJSON/collect),
│                                BackendCall, EarlyStart (backend first, stream after; 3.3)
├── error/                       ProtocolErrorAdvice (per-protocol subclasses live with each protocol)
├── utils/
│   ├── FormatAdapter.java       request field extraction; non-streamed OpenAI/Anthropic bodies
│   └── SessionIdExtractor.java  per-client session ID strategy
├── anthropic/  AnthropicController, AnthropicService, AnthropicSseWriter, AnthropicUtils, AnthropicErrorAdvice
├── openai/     OpenAiController, OpenAiService, OpenAiSseWriter, OpenAiErrorAdvice,
│               OpenAiCompletionsController, OpenAiCompletionsService, OpenAiCompletionSseWriter
├── ollama/     OllamaController, OllamaService, NdjsonWriter, OllamaErrorAdvice
└── gemini/     GeminiController, GeminiService, GeminiAdapter, Gemini{Request,Response}, GeminiErrorAdvice
```

## Testing approach

- **Golden wire transcripts** (`src/test/java/.../golden`, expected output in
  `src/test/resources/golden/<protocol>/<case>.txt`): each protocol's controller driven through
  MockMvc (async SSE/NDJSON completed) over a scripted `ChatBackend`; status, the client-relevant
  headers and the exact body, with ids/timestamps normalized. They were recorded against 2.x and
  guard the wire format: a change to one is a client-visible change. A missing file is recorded
  and the test fails once; delete a file to re-record it. The SSE framing comes from the consuming
  app's Spring: Spring Framework 7 `SseEmitter` writes `data: ` (with a space; 6.x wrote `data:`)
  and still `event:`, so the goldens were updated for the Boot 4 move (both forms are valid SSE).
- Unit tests for the API types, the writers, `Streams`, the advice and each service's decoding,
  plain JUnit (no reflection); `WiringTest` checks the beans wire from component scanning.

## Rebuilding after changes

This library is a dependency of **Ai-router** (`net.blantz:frontend-protocols:3.3.2-SNAPSHOT`). The
composite build (`cd ~/git/ai/cluster-build && ./check-all.sh frontend-protocols`) builds both from
source, and `cd ~/git/ai/cluster-build && ./gradlew :ai-router:bootJar` builds the router jar against
it. A standalone Ai-router build resolves the snapshot that CI publishes to the Forgejo Maven registry
after a passing push to master.

## Licence headers

Every new file carries the licence notice (cluster-build#55; the rule is in `~/git/ai/CLAUDE.md`,
"Licence headers on every new file"). Java: Spotless adds it on compile. Shell, Python, JavaScript
and TypeScript: add `# SPDX-License-Identifier: LGPL-3.0-or-later` and
`# Copyright (C) 2026 Brian Lantz` (`//` in JS/TS) after any `#!` line, or run
`python3 ../cluster-build/ops/lint/licence_headers.py apply .`. CI's lint fails a push without them.
