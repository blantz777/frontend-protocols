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
package net.blantz.protocol.ollama;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import net.blantz.protocol.backend.ChatEvent;
import net.blantz.protocol.backend.ToolCall;
import net.blantz.protocol.stream.EventWriter;
import net.blantz.protocol.tools.ClientToolCodec;
import org.jspecify.annotations.Nullable;

/**
 * Writes an answer as Ollama NDJSON: one {@code "done": false} line per piece (a {@code message}
 * for {@code /api/chat}, a {@code response} for {@code /api/generate}), each flushed right away,
 * then the {@code "done": true} line. Progress is shown as answer text (Ollama clients have no
 * other channel); a failure as Ollama's {@code {"error": "…"}} line.
 */
final class NdjsonWriter extends EventWriter {

  private final OutputStream out;
  private final ObjectMapper mapper;
  private final @Nullable String model;
  private final boolean generate;

  /**
   * Creates the writer.
   *
   * @param out the response stream
   * @param mapper JSON mapper
   * @param model the model echoed in every line
   * @param generate {@code true} for {@code /api/generate} lines, {@code false} for {@code
   *     /api/chat}
   */
  NdjsonWriter(
      final OutputStream out,
      final ObjectMapper mapper,
      final @Nullable String model,
      final boolean generate) {
    super();
    this.out = out;
    this.mapper = mapper;
    this.model = model;
    this.generate = generate;
  }

  /**
   * The {@code /api/chat} line carrying a complete answer, also used for non-streaming replies.
   *
   * @param mapper JSON mapper
   * @param model the model
   * @param content the answer ({@code ""} for the streaming trailer)
   * @return the line's JSON
   */
  static ObjectNode chatDone(
      final ObjectMapper mapper, final @Nullable String model, final String content) {
    final ObjectNode done =
        mapper
            .createObjectNode()
            .put("model", model)
            .put("created_at", Instant.now().toString())
            .put("done", true)
            .put("done_reason", "stop");
    done.putObject("message").put("role", "assistant").put("content", content);
    return done;
  }

  @Override
  protected void open() {
    // NDJSON has no preamble.
  }

  @Override
  protected void writeText(final String text) throws IOException {
    final ObjectNode chunk =
        mapper.createObjectNode().put("model", model).put("created_at", Instant.now().toString());
    if (generate) {
      chunk.put("response", text).put("done", false);
    } else {
      chunk.put("done", false);
      chunk.putObject("message").put("role", "assistant").put("content", text);
    }
    line(chunk);
  }

  /**
   * A {@code "done": false} line with empty content ({@code message.content} or {@code response}):
   * Ollama sends such lines itself and its clients show nothing for them, so it can probe a silent
   * response for a client that has gone (Ai-router#19). A blank line can't: the Ollama CLI's parser
   * rejects it.
   */
  @Override
  protected void writeKeepAlive() throws IOException {
    writeText("");
  }

  @Override
  protected void writeProgress(final String message) throws IOException {
    if (message != null && !message.isEmpty()) writeText(message);
  }

  @Override
  protected void writeToolUse(final ChatEvent.ToolUse toolUse) throws IOException {
    writeError("Tool '" + toolUse.name() + "' cannot be run by this client");
  }

  /** A {@code message.tool_calls} chunk, then the done line. */
  @Override
  protected void writeToolCalls(final List<ToolCall> calls) throws IOException {
    final ObjectNode chunk =
        mapper.createObjectNode().put("model", model).put("created_at", Instant.now().toString());
    final ObjectNode message =
        chunk.putObject("message").put("role", "assistant").put("content", "");
    message.set("tool_calls", ClientToolCodec.ollamaToolCalls(calls));
    chunk.put("done", false);
    line(chunk);
    writeEnd();
  }

  @Override
  protected void writeError(final String message) throws IOException {
    line(mapper.createObjectNode().put("error", message));
  }

  @Override
  protected void writeEnd() throws IOException {
    if (generate) {
      line(
          mapper
              .createObjectNode()
              .put("model", model)
              .put("created_at", Instant.now().toString())
              .put("response", "")
              .put("done", true)
              .put("done_reason", "stop"));
    } else {
      line(chatDone(mapper, model, ""));
    }
  }

  private void line(final ObjectNode json) throws IOException {
    out.write((mapper.writeValueAsString(json) + "\n").getBytes(StandardCharsets.UTF_8));
    out.flush();
  }
}
