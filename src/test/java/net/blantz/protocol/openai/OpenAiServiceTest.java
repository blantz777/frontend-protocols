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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import net.blantz.protocol.backend.ChatRequest;
import net.blantz.protocol.backend.ChatTurn;
import net.blantz.protocol.backend.Protocol;
import net.blantz.protocol.testutil.RecordingBackend;
import net.blantz.protocol.utils.FormatAdapter;
import net.blantz.protocol.utils.SessionIdExtractor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Decoding Chat Completions bodies into {@link ChatRequest}s. */
@DisplayName("OpenAiService")
class OpenAiServiceTest {

  private final RecordingBackend backend = new RecordingBackend("ok");
  private final OpenAiService service =
      new OpenAiService(backend, new FormatAdapter("srv"), new SessionIdExtractor(), 1_000);
  private final ObjectMapper mapper = new ObjectMapper();
  private final MockHttpServletRequest req =
      new MockHttpServletRequest("POST", "/v1/chat/completions");

  private ChatRequest decode(final String json) throws Exception {
    return service.decode(mapper.readTree(json), req);
  }

  @Test
  @DisplayName("history keeps user/assistant text turns before the final user message")
  void history() throws Exception {
    final ChatRequest r =
        decode(
            """
            {"messages":[
              {"role":"system","content":"sys"},
              {"role":"user","content":[{"type":"text","text":"a"},{"type":"image_url"},{"type":"text","text":"b"}]},
              {"role":"tool","content":"t"},
              {"role":"assistant","content":"  "},
              {"role":"assistant","content":"reply"},
              {"role":"user","content":"now"},
              {"role":"assistant","content":"prefill"}]}""");
    assertAll(
        () -> assertEquals(Protocol.OPENAI, r.protocol()),
        () -> assertEquals("now", r.prompt()),
        () ->
            assertEquals(
                List.of(new ChatTurn("user", "a\nb"), new ChatTurn("assistant", "reply")),
                r.history()),
        () -> assertTrue(r.historyAuthoritative()),
        () -> assertTrue(r.sessionId().startsWith("openai:")));
  }

  @Test
  @DisplayName("a body with no user message has no session and no authoritative history")
  void noUserMessage() throws Exception {
    final ChatRequest r = decode("{\"messages\":[{\"role\":\"system\",\"content\":\"s\"}]}");
    assertAll(
        () -> assertNull(r.sessionId()),
        () -> assertFalse(r.historyAuthoritative()),
        () -> assertEquals(List.of(), r.history()));
  }

  @Test
  @DisplayName("a client session with no history leaves memory to the backend")
  void clientSessionNoHistory() throws Exception {
    req.addHeader("X-Session-Id", "abc");
    final ChatRequest r = decode("{\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}");
    assertAll(
        () -> assertEquals("react:abc", r.sessionId()),
        () -> assertFalse(r.historyAuthoritative()));
  }

  @Test
  @DisplayName("a stream with no model names the backend's default model")
  void streamWithoutModel() throws Exception {
    final Object result =
        service.handleChatCompletions(
            mapper.readTree(
                "{\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}"),
            req);
    assertTrue(result instanceof SseEmitter);
    assertTrue(
        service.handleChatCompletions(
                mapper.readTree(
                    "{\"model\":\" \",\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}"),
                req)
            instanceof SseEmitter);
  }

  @Test
  @DisplayName("a non-streamed answer reports the backend's token counts in usage")
  void nonStreamUsage() throws Exception {
    final String body = "{\"model\":\"m\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    final com.fasterxml.jackson.databind.JsonNode zero =
        (com.fasterxml.jackson.databind.JsonNode)
            ((org.springframework.http.ResponseEntity<?>)
                    service.handleChatCompletions(mapper.readTree(body), req))
                .getBody();
    assertEquals(0, zero.path("usage").path("total_tokens").asInt());
    backend.done = new net.blantz.protocol.backend.ChatEvent.Done(7, 40);
    final com.fasterxml.jackson.databind.JsonNode usage =
        ((com.fasterxml.jackson.databind.JsonNode)
                ((org.springframework.http.ResponseEntity<?>)
                        service.handleChatCompletions(mapper.readTree(body), req))
                    .getBody())
            .path("usage");
    assertAll(
        () -> assertEquals(40, usage.path("prompt_tokens").asInt()),
        () -> assertEquals(7, usage.path("completion_tokens").asInt()),
        () -> assertEquals(47, usage.path("total_tokens").asInt()));
  }

  @Test
  @DisplayName("no session at all: the history is not authoritative")
  void noSessionNoAuthority() throws Exception {
    final ChatRequest r =
        decode(
            "{\"messages\":[{\"role\":\"assistant\",\"content\":\"hi\"},"
                + "{\"role\":\"user\",\"content\":\"\"}]}");
    assertAll(
        () -> assertNull(r.sessionId()),
        () -> assertEquals(List.of(new ChatTurn("assistant", "hi")), r.history()),
        () -> assertFalse(r.historyAuthoritative()));
  }

  @Test
  @DisplayName("the first user message, or null without one")
  void firstUserMessage() throws Exception {
    assertAll(
        () ->
            assertNull(
                OpenAiService.firstUserMessage(
                    mapper.readTree("{\"messages\":[{\"role\":\"system\",\"content\":\"s\"}]}"))),
        () ->
            assertEquals(
                "a",
                OpenAiService.firstUserMessage(
                    mapper.readTree(
                        "{\"messages\":[{\"role\":\"user\",\"content\":\"a\"},"
                            + "{\"role\":\"user\",\"content\":\"b\"}]}"))));
  }
}
