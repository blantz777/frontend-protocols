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
import net.blantz.protocol.backend.ChatEvent;
import net.blantz.protocol.backend.ToolCall;
import net.blantz.protocol.stream.EventWriter;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Writes a completion as OpenAI {@code text_completion} SSE events: one per piece of text, a last
 * one with {@code finish_reason} ({@code length} when the backend generated {@code maxTokens}
 * tokens, else {@code stop}) and {@code [DONE]}. A failure is an {@code error} event then {@code
 * [DONE]}.
 */
final class OpenAiCompletionSseWriter extends EventWriter {

  private final SseEmitter emitter;
  private final ObjectMapper mapper;
  private final String model;
  private final @Nullable Integer maxTokens;
  private final String id = OpenAiCompletionsService.completionId();
  private final long created = Instant.now().getEpochSecond();

  OpenAiCompletionSseWriter(
      final SseEmitter emitter,
      final ObjectMapper mapper,
      final String model,
      final @Nullable Integer maxTokens) {
    super();
    this.emitter = emitter;
    this.mapper = mapper;
    this.model = model;
    this.maxTokens = maxTokens;
  }

  @Override
  protected void open() {
    // A completion stream starts with its first piece.
  }

  @Override
  protected void writeText(final String text) throws IOException {
    send(OpenAiCompletionsService.completion(mapper, id, created, model, text, null));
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
    writeError("A completion cannot call tools");
  }

  @Override
  protected void writeToolCalls(final List<ToolCall> calls) throws IOException {
    writeError("A completion cannot call tools");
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
    send(
        OpenAiCompletionsService.completion(
            mapper,
            id,
            created,
            model,
            "",
            OpenAiCompletionsService.finishReason(outputTokens(), maxTokens)));
    emitter.send(SseEmitter.event().data("[DONE]"));
  }

  private void send(final ObjectNode data) throws IOException {
    emitter.send(
        SseEmitter.event().data(mapper.writeValueAsString(data), MediaType.APPLICATION_JSON));
  }
}
