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

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import net.blantz.protocol.backend.ChatEvent;
import net.blantz.protocol.testutil.CapturingEmitter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("AnthropicSseWriter")
class AnthropicSseWriterTest {

  private final CapturingEmitter emitter = new CapturingEmitter();
  private final AnthropicSseWriter writer =
      new AnthropicSseWriter(emitter, new ObjectMapper(), "m", name -> "toolu_1");

  @Test
  @DisplayName("text then a tool call: the text block closes and the tool block is the next index")
  void textThenToolUse() {
    writer.accept(new ChatEvent.Text("Let me check."));
    writer.accept(
        new ChatEvent.ToolUse("mcp__s__t", JsonNodeFactory.instance.objectNode().put("a", 1)));
    final String sent = emitter.sent();
    assertAll(
        () -> assertTrue(sent.contains("{\"type\":\"content_block_stop\",\"index\":0}")),
        () ->
            assertTrue(
                sent.contains(
                    "{\"type\":\"content_block_start\",\"index\":1,\"content_block\":"
                        + "{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"mcp__s__t\"")),
        () -> assertTrue(sent.contains("\"partial_json\":\"{\\\"a\\\":1}\"")),
        () -> assertTrue(sent.contains("\"stop_reason\":\"tool_use\"")));
  }

  @Test
  @DisplayName("progress is a ping")
  void progress() {
    writer.accept(new ChatEvent.Progress("working"));
    assertTrue(emitter.sent().startsWith("event:ping"));
  }

  @Test
  @DisplayName("a keepalive is a ping")
  void keepAlive() throws Exception {
    writer.writeKeepAlive();
    assertTrue(emitter.sent().startsWith("event:ping\ndata: {\"type\":\"ping\"}"));
  }

  @Test
  @DisplayName("an error is an error event")
  void error() {
    writer.accept(new ChatEvent.Error("bad"));
    assertTrue(
        emitter
            .sent()
            .contains(
                "event:error\ndata: {\"type\":\"error\",\"error\":{\"type\":\"api_error\","
                    + "\"message\":\"bad\"}}"));
  }

  @Test
  @DisplayName("each client tool call is its own block, numbered in turn; an error without text")
  void toolCallsAndBareError() throws Exception {
    writer.accept(
        new ChatEvent.ToolCalls(
            java.util.List.of(
                new net.blantz.protocol.backend.ToolCall(
                    null, "a", JsonNodeFactory.instance.objectNode()),
                new net.blantz.protocol.backend.ToolCall(
                    null, "b", JsonNodeFactory.instance.objectNode())),
            null,
            null));
    final String sent = emitter.sent();
    final CapturingEmitter errors = new CapturingEmitter();
    new AnthropicSseWriter(errors, new ObjectMapper(), "m", name -> "toolu_1").writeError(null);
    assertAll(
        () ->
            assertTrue(
                sent.contains("{\"type\":\"content_block_start\",\"index\":1,\"content_block\":"),
                sent),
        () -> assertTrue(sent.contains("\"name\":\"b\""), sent),
        () -> assertTrue(errors.sent().contains("api_error"), errors.sent()));
  }

  @Test
  @DisplayName("an answer without text still has its (empty) text block")
  void emptyAnswer() {
    writer.accept(new ChatEvent.Done(0, null));
    assertTrue(
        emitter.sent().contains("\"content_block\":{\"type\":\"text\",\"text\":\"\"}"),
        emitter.sent());
  }
}
