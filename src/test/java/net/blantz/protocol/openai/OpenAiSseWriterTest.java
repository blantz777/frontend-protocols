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

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import net.blantz.protocol.backend.ChatEvent;
import net.blantz.protocol.testutil.CapturingEmitter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("OpenAiSseWriter")
class OpenAiSseWriterTest {

  private final CapturingEmitter emitter = new CapturingEmitter();
  private final OpenAiSseWriter writer = new OpenAiSseWriter(emitter, new ObjectMapper(), "m");

  @Test
  @DisplayName("progress is an SSE comment")
  void progress() {
    writer.accept(new ChatEvent.Progress("Reviewing 1 of 2"));
    assertTrue(emitter.sent().startsWith(":Reviewing 1 of 2"));
  }

  @Test
  @DisplayName("a keepalive is an SSE comment, for chat and completion streams")
  void keepAlive() throws Exception {
    writer.writeKeepAlive();
    assertTrue(emitter.sent().startsWith(":keepalive"));
    final CapturingEmitter completions = new CapturingEmitter();
    new OpenAiCompletionSseWriter(completions, new ObjectMapper(), "m", null).writeKeepAlive();
    assertTrue(completions.sent().startsWith(":keepalive"));
  }

  @Test
  @DisplayName("a client tool call cannot be carried: it becomes the error event")
  void toolUse() {
    writer.accept(new ChatEvent.ToolUse("t", JsonNodeFactory.instance.objectNode()));
    assertAll(
        () ->
            assertTrue(emitter.sent().contains("\"error\":{\"message\":\"Tool 't' cannot be run")),
        () -> assertTrue(emitter.sent().endsWith("data: [DONE]\n\n")));
  }
}
