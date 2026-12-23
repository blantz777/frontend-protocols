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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import net.blantz.protocol.backend.ChatEvent;
import net.blantz.protocol.backend.ToolCall;
import net.blantz.protocol.stream.EventWriter;
import net.blantz.protocol.tools.ClientToolCodec;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Writes an answer as OpenAI {@code chat.completion.chunk} SSE events: a role chunk, one chunk per
 * piece of text, a {@code finish_reason: "stop"} chunk and {@code [DONE]}. Progress goes out as an
 * SSE comment (keeps the connection alive, invisible to clients); a failure as an {@code error}
 * event followed by {@code [DONE]}.
 */
final class OpenAiSseWriter extends EventWriter {

  private final SseEmitter emitter;
  private final ObjectMapper mapper;
  private final String model;
  private final String chatId =
      "chatcmpl-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
  private final long created = Instant.now().getEpochSecond();

  OpenAiSseWriter(final SseEmitter emitter, final ObjectMapper mapper, final String model) {
    super();
    this.emitter = emitter;
    this.mapper = mapper;
    this.model = model;
  }

  @Override
  protected void open() throws IOException {
    chunk("assistant", "", null);
  }

  @Override
  protected void writeText(final String text) throws IOException {
    chunk(null, text, null);
  }

  @Override
  protected void writeKeepAlive() throws IOException {
    emitter.send(SseEmitter.event().comment("keepalive"));
  }

  @Override
  protected void writeProgress(final String message) throws IOException {
    emitter.send(SseEmitter.event().comment(message));
  }

  @Override
  protected void writeToolUse(final ChatEvent.ToolUse toolUse) throws IOException {
    writeError("Tool '" + toolUse.name() + "' cannot be run by this client");
  }

  /** One delta carrying every {@code tool_calls} entry, then {@code finish_reason: tool_calls}. */
  @Override
  protected void writeToolCalls(final List<ToolCall> calls) throws IOException {
    final ObjectNode delta = mapper.createObjectNode();
    delta.set("tool_calls", ClientToolCodec.openAiToolCalls(calls, true));
    send(chunk(delta, null));
    send(chunk(mapper.createObjectNode(), "tool_calls"));
    emitter.send(SseEmitter.event().data("[DONE]"));
  }

  @Override
  protected void writeError(final String message) throws IOException {
    final ObjectNode root = mapper.createObjectNode();
    root.set("error", OpenAiErrorAdvice.error(mapper, message, "server_error"));
    send(root);
    emitter.send(SseEmitter.event().data("[DONE]"));
  }

  @Override
  protected void writeEnd() throws IOException {
    chunk(null, "", "stop");
    emitter.send(SseEmitter.event().data("[DONE]"));
  }

  private void chunk(
      final @Nullable String role, final String content, final @Nullable String finishReason)
      throws IOException {
    final ObjectNode delta = mapper.createObjectNode();
    if (role != null) delta.put("role", role);
    delta.put("content", content);
    send(chunk(delta, finishReason));
  }

  private ObjectNode chunk(final ObjectNode delta, final @Nullable String finishReason) {
    final ObjectNode choice = mapper.createObjectNode().put("index", 0);
    choice.set("delta", delta);
    choice.put("finish_reason", finishReason); // null → JSON null mid-stream

    final ObjectNode chunk =
        mapper
            .createObjectNode()
            .put("id", chatId)
            .put("object", "chat.completion.chunk")
            .put("created", created)
            .put("model", model);
    chunk.putArray("choices").add(choice);
    return chunk;
  }

  private void send(final ObjectNode data) throws IOException {
    emitter.send(
        SseEmitter.event().data(mapper.writeValueAsString(data), MediaType.APPLICATION_JSON));
  }
}
