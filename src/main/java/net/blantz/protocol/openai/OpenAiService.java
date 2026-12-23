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
package net.blantz.protocol.openai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.blantz.protocol.backend.ChatBackend;
import net.blantz.protocol.backend.ChatRequest;
import net.blantz.protocol.backend.ChatTurn;
import net.blantz.protocol.backend.Protocol;
import net.blantz.protocol.stream.Streams;
import net.blantz.protocol.tools.ClientToolCodec;
import net.blantz.protocol.utils.FormatAdapter;
import net.blantz.protocol.utils.SessionIdExtractor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * The OpenAI Chat Completions wire format: decodes {@code POST /v1/chat/completions} into a {@link
 * ChatRequest}, has the {@link ChatBackend} answer it, and encodes the answer as a {@code
 * chat.completion} (non-streaming) or {@code chat.completion.chunk} SSE events ({@link
 * OpenAiSseWriter}).
 *
 * <p>OpenAI clients resend the whole conversation every turn, so the earlier turns travel as the
 * request's authoritative history. A client that sends no session id (Continue.dev, Spock) gets one
 * derived from its conversation ({@link SessionIdExtractor#fromConversation}); the first turn of
 * such a conversation hands over an empty history, which starts it fresh.
 */
@Service
public class OpenAiService {

  private final ChatBackend backend;
  private final FormatAdapter adapter;
  private final SessionIdExtractor sessionIdExtractor;
  private final long streamTimeoutMs;
  private final ObjectMapper mapper = new ObjectMapper();

  /**
   * Creates an {@code OpenAiService}.
   *
   * @param backend answers the chats
   * @param adapter wire-format translation utility
   * @param sessionIdExtractor per-client session ID strategy
   * @param streamTimeoutMs how long a streamed answer may take ({@code wire.stream.timeout-ms},
   *     default 10 minutes)
   */
  public OpenAiService(
      final ChatBackend backend,
      final FormatAdapter adapter,
      final SessionIdExtractor sessionIdExtractor,
      @Value("${wire.stream.timeout-ms:600000}") final long streamTimeoutMs) {
    this.backend = backend;
    this.adapter = adapter;
    this.sessionIdExtractor = sessionIdExtractor;
    this.streamTimeoutMs = streamTimeoutMs;
  }

  /**
   * Handles {@code POST /v1/chat/completions}: a raw passthrough when the backend takes one (e.g.
   * images for a vision model), else an SSE stream ({@code "stream": true}) or a single {@code
   * chat.completion}.
   *
   * @param body the parsed JSON request body
   * @param req the incoming HTTP request (used for session ID extraction)
   * @return a {@link ResponseEntity} for non-streaming, or an {@link SseEmitter} for streaming
   */
  public Object handleChatCompletions(final JsonNode body, final HttpServletRequest req) {
    final ChatRequest request = decode(body, req);
    final Optional<JsonNode> raw = backend.passthrough(request);
    if (raw.isPresent()) return ResponseEntity.ok(raw.get());

    final String model = request.model();
    if (request.stream()) {
      final String display = model != null && !model.isBlank() ? model : backend.defaultModel();
      return Streams.sse(
          streamTimeoutMs,
          emitter -> new OpenAiSseWriter(emitter, mapper, display),
          backend,
          request);
    }
    final Streams.Reply reply = Streams.collect(backend, request);
    return ResponseEntity.ok(
        adapter.wrapOpenAi(
            reply.text(), model, reply.toolCalls(), reply.outputTokens(), reply.inputTokens()));
  }

  /**
   * Handles {@code GET /v1/models}.
   *
   * @return the backend's models in OpenAI {@code "list"} format
   */
  public ResponseEntity<ObjectNode> handleListModels() {
    return ResponseEntity.ok(adapter.buildModelsList(backend.models()));
  }

  /**
   * Decodes a Chat Completions body.
   *
   * @param body the body
   * @param req the HTTP request
   * @return the request
   */
  ChatRequest decode(final JsonNode body, final HttpServletRequest req) {
    final String convId = adapter.extractConversationId(body);
    String sessionId = sessionIdExtractor.extract(req, convId, req.getHeader("Authorization"));
    boolean derived = false;
    if (sessionId == null) {
      sessionId = sessionIdExtractor.fromConversation(req, firstUserMessage(body));
      derived = true; // only counts with a session (checked below)
    }
    final List<ChatTurn> history = priorTurns(body);
    final ClientToolCodec.Decoded clientTools = ClientToolCodec.openAi(body);
    return ChatRequest.builder(
            Protocol.OPENAI, adapter.extractPrompt(body, FormatAdapter.Format.OPENAI))
        .model(adapter.extractModel(body))
        .sessionId(sessionId)
        // A derived session is keyed by the conversation's first message, so a new conversation
        // that opens the same way reuses it: its first turn's empty history clears it.
        .history(history, sessionId != null && (derived || !history.isEmpty()))
        .stream(body.path("stream").asBoolean(false))
        .rawBody(body)
        .clientTools(clientTools.tools(), clientTools.messages())
        .build();
  }

  /**
   * Returns the user and assistant turns before the request's final user message, oldest first.
   * System and tool messages and blank turns are skipped; image parts reduce to their text.
   */
  private static List<ChatTurn> priorTurns(final JsonNode body) {
    final List<ChatTurn> turns = new ArrayList<>();
    final JsonNode messages = body.path("messages");
    int current = -1;
    for (int i = 0; i < messages.size(); i++) {
      if ("user".equals(messages.get(i).path("role").asText(""))) current = i;
    }
    for (int i = 0; i < current; i++) {
      final JsonNode msg = messages.get(i);
      final String role = msg.path("role").asText("");
      final String text = text(msg.path("content"));
      if (("user".equals(role) || "assistant".equals(role)) && !text.isBlank()) {
        turns.add(new ChatTurn(role, text));
      }
    }
    return turns;
  }

  /** Returns the text of the conversation's first user message, or {@code null} if none. */
  static @Nullable String firstUserMessage(final JsonNode body) {
    for (final JsonNode msg : body.path("messages")) {
      if ("user".equals(msg.path("role").asText(""))) return text(msg.path("content"));
    }
    return null;
  }

  /** Returns a message's text: a plain string, or the text parts of a multimodal content array. */
  private static String text(final JsonNode content) {
    if (!content.isArray()) return content.asText("");
    final StringBuilder sb = new StringBuilder();
    for (final JsonNode part : content) {
      if ("text".equals(part.path("type").asText(""))) {
        if (!sb.isEmpty()) sb.append('\n');
        sb.append(part.path("text").asText(""));
      }
    }
    return sb.toString();
  }
}
