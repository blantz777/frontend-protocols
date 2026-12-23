/*
 * Copyright (C) 2026 Brian Lantz
 *
 * This library is free software: you can redistribute it and/or modify it under
 * the terms of the GNU Lesser General Public License as published by the Free
 * Software Foundation, either version 3 of the License, or (at your option) any
 * later version.
 *
 * This library is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public License for more
 * details.
 *
 * You should have received a copy of the GNU Lesser General Public License along
 * with this library. If not, see <https://www.gnu.org/licenses/>.
 */
package net.blantz.protocol.anthropic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import net.blantz.protocol.backend.ChatBackend;
import net.blantz.protocol.backend.ChatRequest;
import net.blantz.protocol.backend.ModelInfo;
import net.blantz.protocol.backend.PromptTooLongException;
import net.blantz.protocol.backend.Protocol;
import net.blantz.protocol.stream.EarlyStart;
import net.blantz.protocol.stream.Streams;
import net.blantz.protocol.tools.ClientToolCodec;
import net.blantz.protocol.utils.FormatAdapter;
import net.blantz.protocol.utils.SessionIdExtractor;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * The Anthropic Messages wire format, as Claude Code speaks it: decodes {@code POST /v1/messages}
 * into a {@link ChatRequest} — the user text without Claude Code's meta-content, a slash-command
 * tool, a {@code tool_result} follow-up — has the {@link ChatBackend} answer it, and encodes the
 * answer as a {@code message} (non-streaming) or Anthropic SSE ({@link AnthropicSseWriter}).
 *
 * <p>A streaming request carries {@link ChatRequest.Flag#CLIENT_TOOLS}: Claude Code runs MCP tools
 * itself, so the backend answers a tool request with a {@link
 * net.blantz.protocol.backend.ChatEvent.ToolUse}, which goes out as a {@code tool_use} block.
 *
 * <p><b>Duplicate requests.</b> Claude Code routinely sends two parallel {@code /v1/messages}
 * requests for one prompt. Two wire-level consequences are handled here, because both are about ids
 * only the wire format has: both {@code tool_use} answers must carry the <em>same</em> id (Claude
 * Code deduplicates by id and calls the tool once), and a duplicate {@code tool_result} follow-up
 * (same {@code tool_use_id}) gets an empty message instead of a second answer. Keeping a duplicate
 * specialist request from answering twice is the backend's business: it depends on the route, and
 * protects the backend's memory.
 */
@Service
public class AnthropicService {

  private static final Logger log = LoggerFactory.getLogger(AnthropicService.class);

  /** How long a {@code tool_use} id or a {@code tool_result} id is remembered for duplicates. */
  static final long DEDUP_WINDOW_MS = 30_000;

  private record Seen(long timestamp, String toolId) {}

  private final ChatBackend backend;
  private final FormatAdapter adapter;
  private final SessionIdExtractor sessionIdExtractor;
  private final AnthropicUtils utils;
  private final long streamTimeoutMs;
  private final ObjectMapper mapper = new ObjectMapper();
  private final Map<String, Seen> recent = new ConcurrentHashMap<>();
  private LongSupplier clock = System::currentTimeMillis;
  private long earlyErrorMs = 1000;

  /**
   * Creates an {@code AnthropicService}.
   *
   * @param backend answers the chats
   * @param adapter wire-format translation utility
   * @param sessionIdExtractor per-client session ID strategy
   * @param utils Claude Code prompt parsing helpers
   * @param streamTimeoutMs how long a streamed answer may take ({@code wire.stream.timeout-ms},
   *     default 10 minutes)
   */
  public AnthropicService(
      final ChatBackend backend,
      final FormatAdapter adapter,
      final SessionIdExtractor sessionIdExtractor,
      final AnthropicUtils utils,
      @Value("${wire.stream.timeout-ms:600000}") final long streamTimeoutMs) {
    this.backend = backend;
    this.adapter = adapter;
    this.sessionIdExtractor = sessionIdExtractor;
    this.utils = utils;
    this.streamTimeoutMs = streamTimeoutMs;
  }

  /**
   * How long a streamed request waits for an immediate failure before its stream opens ({@code
   * wire.anthropic.early-error-ms}, default 1 s). A prompt longer than the model's window is
   * refused within it and answered with HTTP 400 {@code invalid_request_error} ("prompt is too
   * long"), which Claude Code compacts on; an error inside an open stream it only retries. The wait
   * delays the stream's first bytes, not the answer: the backend works meanwhile.
   *
   * @param earlyErrorMs the wait; {@code 0} opens the stream at once
   */
  @Value("${wire.anthropic.early-error-ms:1000}")
  public void setEarlyErrorMs(final long earlyErrorMs) {
    this.earlyErrorMs = earlyErrorMs;
  }

  /** Replaces the millisecond clock the duplicate windows run on (for tests). */
  void useClock(final LongSupplier millis) {
    this.clock = millis;
  }

  // ── Entry point ───────────────────────────────────────────────────────────

  /**
   * Handles {@code POST /v1/messages}.
   *
   * @param body the parsed JSON request body
   * @param req the incoming HTTP request (used for session ID and API-key extraction)
   * @return a {@link ResponseEntity} for non-streaming, or an {@link SseEmitter} for streaming
   */
  public Object handleMessages(final JsonNode body, final HttpServletRequest req) {
    final ChatRequest request = decode(body, req);
    final String display = display(request.model());

    if (request.toolResult() != null && isDuplicateToolResult(body, request.sessionId())) {
      return Streams.sse(
          streamTimeoutMs, emitter -> writer(emitter, display, request.sessionId()).writeEmpty());
    }
    if (request.stream()) {
      final EarlyStart call = Streams.start(sink -> backend.chat(request, sink));
      if (call.earlyFailure(earlyErrorMs) instanceof PromptTooLongException tooLong) {
        throw tooLong; // AnthropicErrorAdvice: HTTP 400 invalid_request_error
      }
      return Streams.sse(
          streamTimeoutMs,
          emitter -> writer(emitter, display, request.sessionId()),
          call.attached());
    }
    final Streams.Reply reply = Streams.collect(backend, request);
    return ResponseEntity.ok(
        adapter.wrapAnthropic(
            reply.text(),
            request.model(),
            reply.toolCalls(),
            reply.outputTokens(),
            reply.inputTokens()));
  }

  /**
   * Decodes a Messages body. Claude Code's history (tool-heavy, often hundreds of KB) is not
   * forwarded: the backend keeps the session's memory itself.
   *
   * @param body the body
   * @param req the HTTP request
   * @return the request
   */
  ChatRequest decode(final JsonNode body, final HttpServletRequest req) {
    final String claudeSession = sessionIdExtractor.claudeCodeSession(req, body);
    final String sessionId =
        claudeSession != null
            ? claudeSession
            : sessionIdExtractor.extract(req, null, req.getHeader("x-api-key"));
    final boolean stream = body.path("stream").asBoolean(false);

    final String toolResult = utils.extractToolResultText(body);
    final String rawPrompt = adapter.extractPrompt(body, FormatAdapter.Format.ANTHROPIC);
    String slashTool = null;
    String prompt = utils.stripSystemReminders(rawPrompt);
    if (toolResult == null) {
      slashTool = utils.extractSlashCommandTool(rawPrompt);
      if (slashTool != null) {
        String slashArgs = utils.extractSlashCommandArgs(rawPrompt);
        if (slashArgs == null) slashArgs = utils.extractInlineSlashCommandArgs(rawPrompt);
        if (slashArgs != null) prompt = slashArgs;
      }
    }
    final ChatRequest.Builder builder =
        ChatRequest.builder(Protocol.ANTHROPIC, prompt)
            .model(stripClaudePrefix(adapter.extractModel(body)))
            .sessionId(sessionId != null ? sessionId : UUID.randomUUID().toString())
            .stream(stream)
            .rawBody(body)
            .slashTool(slashTool);
    if (toolResult != null) {
      builder.toolResult(
          new ChatRequest.ToolResult(
              extractCalledToolName(body), toolResult, extractMostRecentUserQuestion(body)));
    }
    final ClientToolCodec.Decoded clientTools = ClientToolCodec.anthropic(body);
    builder.clientTools(clientTools.tools(), clientTools.messages());
    // output_config also carries settings such as {"effort":"high"} on every Claude Code request;
    // only a format (a JSON schema, e.g. the title request) makes it structured output.
    if (body.path("output_config").has("format")) builder.flag(ChatRequest.Flag.STRUCTURED_OUTPUT);
    if (stream) builder.flag(ChatRequest.Flag.CLIENT_TOOLS);
    if (isSideRequest(body, stream, toolResult, clientTools)) {
      builder.flag(ChatRequest.Flag.AUXILIARY);
    }
    return builder.build();
  }

  /**
   * Whether a request is one of Claude Code's background jobs (the progress summary behind its
   * notifications, the permission classifier): unstreamed, with its own system prompt and no tools.
   * The user's own turns always stream. These must not trigger the backend's keyword tools: the
   * progress summary starts "Current state: …", which reads as a request for current news.
   */
  private static boolean isSideRequest(
      final JsonNode body,
      final boolean stream,
      final @Nullable String toolResult,
      final ClientToolCodec.Decoded clientTools) {
    if (stream || toolResult != null || !clientTools.tools().isEmpty()) return false;
    final JsonNode system = body.path("system");
    return system.isArray() ? !system.isEmpty() : !system.asText("").isBlank();
  }

  private AnthropicSseWriter writer(
      final SseEmitter emitter, final String display, final @Nullable String sessionId) {
    return new AnthropicSseWriter(emitter, mapper, display, name -> toolUseId(sessionId, name));
  }

  /**
   * The id for a {@code tool_use} block: the one already sent for this session and tool within the
   * window (a parallel duplicate request), else a new one.
   */
  private String toolUseId(final @Nullable String sessionId, final String toolName) {
    final long now = clock.getAsLong();
    final String key = sessionId + ":" + toolName;
    final Seen pending = recent.get(key);
    if (pending != null && now - pending.timestamp() < DEDUP_WINDOW_MS) {
      log.info(
          "AnthropicService: dedup — replaying tool_use '{}' id={}", toolName, pending.toolId());
      return pending.toolId();
    }
    recent.values().removeIf(e -> now - e.timestamp() > DEDUP_WINDOW_MS);
    final String toolId = "toolu_" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
    recent.put(key, new Seen(now, toolId));
    return toolId;
  }

  /** Whether this {@code tool_result} id was already answered within the window. */
  private boolean isDuplicateToolResult(final JsonNode body, final @Nullable String sessionId) {
    final String toolUseId = extractToolUseId(body);
    if (toolUseId == null) return false;
    final String key = sessionId + ":result:" + toolUseId;
    final long now = clock.getAsLong();
    final Seen existing = recent.get(key);
    if (existing != null && now - existing.timestamp() < DEDUP_WINDOW_MS) {
      log.info("AnthropicService: dedup — suppressing duplicate tool_result for id={}", toolUseId);
      return true;
    }
    recent.put(key, new Seen(now, toolUseId));
    return false;
  }

  // ── Model catalogue ───────────────────────────────────────────────────────

  /**
   * Handles {@code GET /v1/models} for Anthropic clients (called via {@link
   * net.blantz.protocol.SharedController}).
   *
   * <p>Every model ID is prefixed with {@code "claude-"} so Claude Code's model picker accepts and
   * displays them (the picker silently ignores IDs that don't start with {@code claude} or {@code
   * anthropic}). {@link #stripClaudePrefix(String)} removes the prefix again on the way in.
   *
   * @return a {@code 200 OK} response containing the Anthropic-format model list
   */
  public ResponseEntity<ObjectNode> handleListModels() {
    final List<ModelInfo> entries = backend.models();
    final String created = Instant.now().toString();

    final ArrayNode data = mapper.createArrayNode();
    for (final ModelInfo entry : entries) {
      final ObjectNode model = data.addObject();
      model.put("type", "model");
      model.put("id", "claude-" + entry.id());
      // display_name = left column in the Claude Code model picker: the model name/alias, not the
      // backend description.
      model.put("display_name", entry.id());
      model.put("created_at", created);
    }

    final ObjectNode response = mapper.createObjectNode();
    response.set("data", data);
    response.put("has_more", false);
    if (!data.isEmpty()) {
      response.put("first_id", data.get(0).path("id").asText());
      response.put("last_id", data.get(data.size() - 1).path("id").asText());
    } else {
      response.putNull("first_id");
      response.putNull("last_id");
    }
    return ResponseEntity.ok(response);
  }

  /**
   * Handles {@code POST /v1/messages/count_tokens} — an approximate input-token count (~4
   * characters per token over the {@code system} prompt and all {@code messages} content), which
   * Claude Code uses for context-window bookkeeping.
   *
   * @param body the parsed Anthropic request body (same shape as {@code POST /v1/messages})
   * @return a {@code 200 OK} response of the form {@code {"input_tokens": N}}
   */
  public ResponseEntity<ObjectNode> countTokens(final JsonNode body) {
    int chars = textLength(body.path("system"));
    for (final JsonNode message : body.path("messages")) {
      chars += textLength(message.path("content"));
    }
    final ObjectNode response = mapper.createObjectNode();
    response.put("input_tokens", Math.max(1, chars / 4));
    return ResponseEntity.ok(response);
  }

  private static int textLength(final JsonNode node) {
    int length = 0;
    if (node.isTextual()) {
      length = node.asText().length();
    } else if (node.isArray()) {
      for (final JsonNode block : node) {
        if (block.isTextual()) {
          length += block.asText().length();
        } else if (block.path("text").isTextual()) {
          length += block.path("text").asText().length();
        }
      }
    }
    return length;
  }

  /**
   * Strips the {@code "claude-"} prefix that {@link #handleListModels()} adds for Claude Code
   * picker compatibility, unless the remaining stem identifies a real Anthropic model family
   * (sonnet / opus / haiku): {@code claude-planner} → {@code planner}, {@code claude-qwen2.5:7b} →
   * {@code qwen2.5:7b}, {@code claude-sonnet-4-6} unchanged.
   *
   * @param model the model from the request (may be {@code null})
   * @return the model to route by
   */
  static String stripClaudePrefix(final String model) {
    if (model == null || !model.startsWith("claude-")) return model;
    final String stem = model.substring("claude-".length());
    final boolean isRealClaude =
        stem.contains("sonnet") || stem.contains("opus") || stem.contains("haiku");
    return isRealClaude ? model : stem;
  }

  private String display(final @Nullable String model) {
    return model != null && !model.isBlank() ? model : backend.defaultModel();
  }

  // ── tool_result parsing ───────────────────────────────────────────────────

  /** The bare name of the tool the assistant last called ({@code mcp__server__} removed). */
  private static @Nullable String extractCalledToolName(final JsonNode body) {
    final JsonNode messages = body.path("messages");
    for (int i = messages.size() - 1; i >= 0; i--) {
      final JsonNode msg = messages.get(i);
      if (!"assistant".equals(msg.path("role").asText())) continue;
      for (final JsonNode block : msg.path("content")) {
        if ("tool_use".equals(block.path("type").asText())) {
          final String qualifiedName = block.path("name").asText("");
          final int sep = qualifiedName.lastIndexOf("__");
          return sep >= 0 ? qualifiedName.substring(sep + 2) : qualifiedName;
        }
      }
    }
    return null;
  }

  /** The id of the last message's first {@code tool_result} (there is one: it is a tool result). */
  private static @Nullable String extractToolUseId(final JsonNode body) {
    final JsonNode messages = body.path("messages");
    String id = "";
    for (final JsonNode block : messages.get(messages.size() - 1).path("content")) {
      if ("tool_result".equals(block.path("type").asText())) {
        id = block.path("tool_use_id").asText("");
        break;
      }
    }
    return id.isBlank() ? null : id;
  }

  /** The most recent user message that isn't only tool results, as Claude Code's user typed it. */
  private @Nullable String extractMostRecentUserQuestion(final JsonNode body) {
    final JsonNode messages = body.path("messages");
    for (int i = messages.size() - 1; i >= 0; i--) {
      final JsonNode msg = messages.get(i);
      if (!"user".equals(msg.path("role").asText())) continue;
      final JsonNode content = msg.path("content");
      if (content.isTextual()) {
        final String question = userText(content.asText());
        if (question != null) return question;
        continue;
      }
      // Blocks: a message of only tool results has no text block, so it is passed over.
      for (final JsonNode block : content) {
        if ("text".equals(block.path("type").asText())) {
          final String question = userText(block.path("text").asText(""));
          if (question != null) return question;
        }
      }
    }
    return null;
  }

  private @Nullable String userText(final String raw) {
    final String cmdArgs = utils.extractSlashCommandArgs(raw);
    if (cmdArgs != null) return cmdArgs;
    final String stripped = utils.stripSystemReminders(raw);
    return stripped.isBlank() ? null : stripped;
  }
}
