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
package net.blantz.protocol.backend;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("ChatRequest")
class ChatRequestTest {

  @Test
  @DisplayName("the builder sets every field")
  void builder() {
    final ChatRequest.ToolResult result = new ChatRequest.ToolResult("t", "r", "q");
    final ChatRequest r =
        ChatRequest.builder(Protocol.ANTHROPIC, "p")
            .model("m")
            .sessionId("s")
            .images(List.of("i"))
            .history(List.of(new ChatTurn("user", "h")), true)
            .stream(true)
            .rawBody(JsonNodeFactory.instance.objectNode())
            .flag(ChatRequest.Flag.CLIENT_TOOLS)
            .slashTool("tool")
            .toolResult(result)
            .build();
    assertAll(
        () -> assertEquals(Protocol.ANTHROPIC, r.protocol()),
        () -> assertEquals("p", r.prompt()),
        () -> assertEquals("m", r.model()),
        () -> assertEquals("s", r.sessionId()),
        () -> assertEquals(List.of("i"), r.images()),
        () -> assertEquals(1, r.history().size()),
        () -> assertTrue(r.historyAuthoritative()),
        () -> assertTrue(r.stream()),
        () -> assertTrue(r.rawBody().isObject()),
        () -> assertTrue(r.has(ChatRequest.Flag.CLIENT_TOOLS)),
        () -> assertFalse(r.has(ChatRequest.Flag.AUXILIARY)),
        () -> assertEquals("tool", r.slashTool()),
        () -> assertEquals(result, r.toolResult()));
  }

  @Test
  @DisplayName("collections default to empty and are copied")
  void defaults() {
    final List<String> images = new ArrayList<>(List.of("a"));
    final ChatRequest r =
        new ChatRequest(
            Protocol.OPENAI,
            null,
            null,
            "p",
            images,
            null,
            false,
            false,
            null,
            null,
            null,
            null,
            null,
            null);
    images.add("b");
    assertAll(
        () -> assertEquals(List.of("a"), r.images()),
        () -> assertEquals(List.of(), r.history()),
        () -> assertEquals(java.util.Set.of(), r.flags()),
        () -> assertNull(r.model()),
        () ->
            assertEquals(
                List.of(),
                new ChatRequest(
                        Protocol.OPENAI,
                        null,
                        null,
                        "p",
                        null,
                        null,
                        false,
                        false,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null)
                    .images()));
  }

  @Test
  @DisplayName("a turn without images has an empty image list")
  void chatTurn() {
    assertAll(
        () -> assertEquals(List.of(), new ChatTurn("user", "x").images()),
        () -> assertEquals(List.of(), new ChatTurn("user", "x", null).images()),
        () -> assertEquals(List.of("i"), new ChatTurn("user", "x", List.of("i")).images()));
  }

  @Test
  @DisplayName("ChatException carries its message")
  void chatException() {
    assertEquals("m", new ChatException("m").getMessage());
  }

  @Test
  @DisplayName("client tools: none offered by default; the value records default their nulls")
  void valueDefaults() {
    final com.fasterxml.jackson.databind.node.ObjectNode schema =
        JsonNodeFactory.instance.objectNode();
    final ToolSpec spec = new ToolSpec("t", "desc", schema);
    final CompletionRequest completion =
        new CompletionRequest(Protocol.OLLAMA, null, null, null, null, null, null, true, false);
    assertAll(
        () -> assertFalse(ChatRequest.builder(Protocol.OPENAI, "p").build().hasClientTools()),
        () ->
            assertTrue(
                ChatRequest.builder(Protocol.OPENAI, "p")
                    .clientTools(List.of(spec), List.of())
                    .build()
                    .hasClientTools()),
        () -> assertEquals("desc", spec.description()),
        () -> assertEquals("", new ToolSpec("t", null, schema).description()),
        () -> assertEquals("", completion.model()),
        () -> assertEquals("", completion.prompt()),
        () -> assertEquals(List.of(), completion.stop()),
        () ->
            assertEquals(
                "m",
                new CompletionRequest(
                        Protocol.OLLAMA, "m", "p", null, null, null, null, true, false)
                    .model()),
        () ->
            assertEquals(
                "p",
                new CompletionRequest(
                        Protocol.OLLAMA, "m", "p", null, null, null, null, true, false)
                    .prompt()),
        () ->
            assertEquals(
                List.of("x"),
                new CompletionRequest(
                        Protocol.OLLAMA, "m", "p", null, null, null, List.of("x"), true, false)
                    .stop()));
  }
}
