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

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import net.blantz.protocol.backend.ChatEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("NdjsonWriter")
class NdjsonWriterTest {

  private final ByteArrayOutputStream out = new ByteArrayOutputStream();

  @Test
  @DisplayName("progress is shown as answer text; an empty progress message is skipped")
  void progress() {
    final NdjsonWriter writer = new NdjsonWriter(out, new ObjectMapper(), "m", false);
    writer.accept(new ChatEvent.Progress(""));
    writer.accept(new ChatEvent.Progress(null));
    writer.accept(new ChatEvent.Progress("Reviewing"));
    assertAll(
        () -> assertEquals(1, out.toString(StandardCharsets.UTF_8).split("\n").length),
        () ->
            assertTrue(out.toString(StandardCharsets.UTF_8).contains("\"content\":\"Reviewing\"")));
  }

  @Test
  @DisplayName("a client tool call cannot be carried: it becomes the error line")
  void toolUse() {
    new NdjsonWriter(out, new ObjectMapper(), "m", true)
        .accept(new ChatEvent.ToolUse("t", JsonNodeFactory.instance.objectNode()));
    assertEquals(
        "{\"error\":\"Tool 't' cannot be run by this client\"}\n",
        out.toString(StandardCharsets.UTF_8));
  }

  @Test
  @DisplayName(
      "the keepalive is an empty, not-done line: message content for chat, response for generate")
  void keepAlive() throws Exception {
    final NdjsonWriter chat = new NdjsonWriter(out, new ObjectMapper(), "m", false);
    chat.writeKeepAlive();
    final ObjectMapper json = new ObjectMapper();
    final com.fasterxml.jackson.databind.JsonNode line =
        json.readTree(out.toString(StandardCharsets.UTF_8).strip());
    assertAll(
        () -> assertEquals("", line.path("message").path("content").asText("x")),
        () -> assertEquals("assistant", line.path("message").path("role").asText()),
        () -> assertEquals(false, line.path("done").asBoolean(true)));
    out.reset();
    new NdjsonWriter(out, json, "m", true).writeKeepAlive();
    final com.fasterxml.jackson.databind.JsonNode gen =
        json.readTree(out.toString(StandardCharsets.UTF_8).strip());
    assertAll(
        () -> assertEquals("", gen.path("response").asText("x")),
        () -> assertEquals(false, gen.path("done").asBoolean(true)));
  }

  @Test
  @DisplayName("every line is flushed to the client at once")
  void flushed() {
    final java.io.BufferedOutputStream buffered = new java.io.BufferedOutputStream(out, 8192);
    new NdjsonWriter(buffered, new ObjectMapper(), "m", false).accept(new ChatEvent.Text("hi"));
    assertTrue(
        out.toString(StandardCharsets.UTF_8).contains("\"content\":\"hi\""),
        out.toString(StandardCharsets.UTF_8));
  }
}
