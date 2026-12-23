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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import net.blantz.protocol.backend.ChatEvent;
import net.blantz.protocol.backend.CompletionRequest;
import net.blantz.protocol.backend.ToolCall;
import net.blantz.protocol.testutil.CapturingEmitter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** Decoding legacy completion requests and the completion stream's non-text events. */
@DisplayName("OpenAiCompletionsService")
class OpenAiCompletionsServiceTest {

  private final ObjectMapper mapper = new ObjectMapper();
  private final OpenAiCompletionsService service =
      new OpenAiCompletionsService(Optional.empty(), Optional.empty(), 1_000);

  @Test
  @DisplayName("decode keeps the suffix and only the text stop sequences")
  void decode() throws Exception {
    final CompletionRequest r =
        service.decodeCompletion(
            mapper.readTree("{\"prompt\":\"p\",\"suffix\":\"s\",\"stop\":[\"\\n\",7]}"));
    assertAll(
        () -> assertEquals("s", r.suffix()),
        () -> assertEquals(List.of("\n"), r.stop()),
        () -> assertNull(service.decodeCompletion(mapper.readTree("{\"prompt\":\"p\"}")).suffix()),
        () ->
            assertNull(
                service
                    .decodeCompletion(mapper.readTree("{\"prompt\":\"p\",\"suffix\":null}"))
                    .suffix()));
  }

  @Test
  @DisplayName("an embedding input that is an object is rejected")
  void objectInput() throws Exception {
    final ResponseStatusException e =
        assertThrows(
            ResponseStatusException.class,
            () -> OpenAiCompletionsService.inputs(mapper.readTree("{\"a\":\"x\"}")));
    assertEquals(400, e.getStatusCode().value());
  }

  @Test
  @DisplayName("the stream shows progress as a comment; a tool call is an in-band error")
  void streamEvents() {
    final CapturingEmitter progress = new CapturingEmitter();
    new OpenAiCompletionSseWriter(progress, mapper, "m", null)
        .accept(new ChatEvent.Progress("working"));
    final CapturingEmitter toolUse = new CapturingEmitter();
    new OpenAiCompletionSseWriter(toolUse, mapper, "m", null)
        .accept(new ChatEvent.ToolUse("t", mapper.createObjectNode()));
    final CapturingEmitter toolCalls = new CapturingEmitter();
    new OpenAiCompletionSseWriter(toolCalls, mapper, "m", null)
        .accept(
            new ChatEvent.ToolCalls(
                List.of(new ToolCall("c", "t", mapper.createObjectNode())), null, null));
    assertAll(
        () -> assertTrue(progress.sent().contains("working"), progress.sent()),
        () -> assertTrue(toolUse.sent().contains("A completion cannot call tools"), toolUse.sent()),
        () ->
            assertTrue(
                toolCalls.sent().contains("A completion cannot call tools"), toolCalls.sent()));
  }
}
