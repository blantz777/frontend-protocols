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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;
import net.blantz.protocol.backend.ChatEvent;
import net.blantz.protocol.backend.ToolCall;
import net.blantz.protocol.stream.EventWriter;
import net.blantz.protocol.tools.ClientToolCodec;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Writes an answer as Anthropic Messages SSE events: {@code message_start}; a text block ({@code
 * content_block_start}, {@code ping}, one {@code text_delta} per piece, {@code content_block_stop})
 * and/or a {@code tool_use} block; {@code message_delta} with the stop reason and output tokens;
 * {@code message_stop}. Progress and keepalives go out as {@code ping}; a failure as an {@code
 * error} event.
 */
final class AnthropicSseWriter extends EventWriter {

  /** Output tokens reported for a tool call (the call's JSON is short). */
  private static final int TOOL_USE_TOKENS = 10;

  private final SseEmitter emitter;
  private final ObjectMapper mapper;
  private final String model;
  private final UnaryOperator<String> toolIds;
  private int blockIndex;
  private boolean textBlockOpen;

  /**
   * Creates the writer.
   *
   * @param emitter the emitter
   * @param mapper JSON mapper
   * @param model the model named in {@code message_start}
   * @param toolIds gives the {@code tool_use} id for a tool name (so a duplicate request replays
   *     the id of the first)
   */
  AnthropicSseWriter(
      final SseEmitter emitter,
      final ObjectMapper mapper,
      final String model,
      final UnaryOperator<String> toolIds) {
    super();
    this.emitter = emitter;
    this.mapper = mapper;
    this.model = model;
    this.toolIds = toolIds;
  }

  /**
   * Writes a complete message with no content — the answer to a duplicate request whose original
   * already got the real one.
   *
   * @throws IOException if the client is gone
   */
  void writeEmpty() throws IOException {
    open();
    messageEnd("end_turn", 0);
  }

  @Override
  protected void open() throws IOException {
    final ObjectNode ms = mapper.createObjectNode().put("type", "message_start");
    final ObjectNode msg = ms.putObject("message");
    msg.put("id", "msg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 24))
        .put("type", "message")
        .put("role", "assistant")
        .put("model", model);
    msg.putNull("stop_reason").putNull("stop_sequence").putArray("content");
    msg.putObject("usage").put("input_tokens", 0).put("output_tokens", 1);
    send("message_start", ms);
  }

  @Override
  protected void writeText(final String text) throws IOException {
    openTextBlock();
    final ObjectNode delta = block("content_block_delta");
    delta.putObject("delta").put("type", "text_delta").put("text", text);
    send("content_block_delta", delta);
  }

  @Override
  protected void writeProgress(final String message) throws IOException {
    send("ping", mapper.createObjectNode().put("type", "ping"));
  }

  @Override
  protected void writeKeepAlive() throws IOException {
    send("ping", mapper.createObjectNode().put("type", "ping"));
  }

  @Override
  protected void writeToolUse(final ChatEvent.ToolUse toolUse) throws IOException {
    closeTextBlock();
    toolUseBlock(toolIds.apply(toolUse.name()), toolUse.name(), toolUse.input());
    messageEnd("tool_use", TOOL_USE_TOKENS);
  }

  private void toolUseBlock(final String id, final String name, final Object input)
      throws IOException {
    final ObjectNode start = block("content_block_start");
    final ObjectNode cb = start.putObject("content_block");
    cb.put("type", "tool_use").put("id", id).put("name", name);
    cb.putObject("input");
    send("content_block_start", start);

    final ObjectNode delta = block("content_block_delta");
    delta
        .putObject("delta")
        .put("type", "input_json_delta")
        .put("partial_json", input == null ? "{}" : mapper.writeValueAsString(input));
    send("content_block_delta", delta);
    send("content_block_stop", block("content_block_stop"));
  }

  /**
   * One {@code tool_use} block per call, each with a new id, then {@code stop_reason: tool_use}.
   */
  @Override
  protected void writeToolCalls(final List<ToolCall> calls) throws IOException {
    closeTextBlock();
    for (final ToolCall call : calls) {
      toolUseBlock(ClientToolCodec.anthropicId(), call.name(), call.arguments());
      blockIndex++;
    }
    messageEnd("tool_use", outputTokens());
  }

  @Override
  protected void writeError(final String message) throws IOException {
    final String type =
        message != null && message.startsWith("prompt is too long")
            ? "invalid_request_error"
            : "api_error";
    send("error", AnthropicErrorAdvice.error(mapper, type, message));
  }

  @Override
  protected void writeEnd() throws IOException {
    openTextBlock(); // no-op when text was written; else the empty block clients expect
    closeTextBlock();
    messageEnd("end_turn", outputTokens());
  }

  private void openTextBlock() throws IOException {
    if (textBlockOpen) return;
    textBlockOpen = true;
    final ObjectNode start = block("content_block_start");
    start.putObject("content_block").put("type", "text").put("text", "");
    send("content_block_start", start);
    send("ping", mapper.createObjectNode().put("type", "ping"));
  }

  private void closeTextBlock() throws IOException {
    if (!textBlockOpen) return;
    textBlockOpen = false;
    send("content_block_stop", block("content_block_stop"));
    blockIndex++;
  }

  private void messageEnd(final String stopReason, final int outputTokens) throws IOException {
    final ObjectNode msgDelta = mapper.createObjectNode().put("type", "message_delta");
    msgDelta.putObject("delta").put("stop_reason", stopReason).putNull("stop_sequence");
    final ObjectNode usage = msgDelta.putObject("usage");
    // The prompt's real size, so Claude Code knows how full the window is and compacts in time.
    final Integer input = inputTokens();
    if (input != null) usage.put("input_tokens", input);
    usage.put("output_tokens", outputTokens);
    send("message_delta", msgDelta);
    send("message_stop", mapper.createObjectNode().put("type", "message_stop"));
  }

  private ObjectNode block(final String type) {
    return mapper.createObjectNode().put("type", type).put("index", blockIndex);
  }

  private void send(final String event, final ObjectNode data) throws IOException {
    emitter.send(
        SseEmitter.event()
            .name(event)
            .data(mapper.writeValueAsString(data), MediaType.APPLICATION_JSON));
  }
}
