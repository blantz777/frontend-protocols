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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import net.blantz.protocol.backend.ChatRequest;
import net.blantz.protocol.backend.ChatTurn;
import net.blantz.protocol.testutil.RecordingBackend;
import net.blantz.protocol.utils.FormatAdapter;
import net.blantz.protocol.utils.SessionIdExtractor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** Decoding Ollama chat bodies, and the handshake stubs. */
@DisplayName("OllamaService")
class OllamaServiceTest {

  private final OllamaService service =
      new OllamaService(
          new RecordingBackend("ok"), new FormatAdapter("srv"), new SessionIdExtractor());
  private final ObjectMapper mapper = new ObjectMapper();

  @Test
  @DisplayName("the last user message (with its images) is the prompt; system messages are dropped")
  void decode() throws Exception {
    final ChatRequest r =
        service.decodeChat(
            mapper.readTree(
                """
                {"model":"auto","messages":[
                  {"role":"system","content":"sys"},
                  {"role":"user","content":"look","images":["i1"]},
                  {"role":"assistant","content":"a cat"},
                  {"role":"user","content":"and now?","images":["i2"]}]}"""),
            new MockHttpServletRequest("POST", "/api/chat"));
    assertAll(
        () -> assertEquals("and now?", r.prompt()),
        () -> assertEquals(List.of("i2"), r.images()),
        () ->
            assertEquals(
                List.of(
                    new ChatTurn("user", "look", List.of("i1")),
                    new ChatTurn("assistant", "a cat")),
                r.history()),
        () -> assertTrue(r.historyAuthoritative()),
        () ->
            assertEquals(
                new net.blantz.protocol.utils.SessionIdExtractor()
                    .fromConversation(new MockHttpServletRequest(), "ollama", "look"),
                r.sessionId()));
  }

  @Test
  @DisplayName("each conversation from one machine has its own session, history authoritative")
  void sessionPerConversation() throws Exception {
    final ChatRequest a =
        service.decodeChat(
            mapper.readTree("{\"messages\":[{\"role\":\"user\",\"content\":\"hello\"}]}"),
            new MockHttpServletRequest("POST", "/api/chat"));
    final ChatRequest b =
        service.decodeChat(
            mapper.readTree("{\"messages\":[{\"role\":\"user\",\"content\":\"other\"}]}"),
            new MockHttpServletRequest("POST", "/api/chat"));
    final MockHttpServletRequest withHeader = new MockHttpServletRequest("POST", "/api/chat");
    withHeader.addHeader("X-Session-Id", "s1");
    final ChatRequest c =
        service.decodeChat(
            mapper.readTree("{\"messages\":[{\"role\":\"user\",\"content\":\"hello\"}]}"),
            withHeader);
    final ChatRequest noUser =
        service.decodeChat(
            mapper.readTree("{\"messages\":[{\"role\":\"system\",\"content\":\"x\"}]}"),
            new MockHttpServletRequest("POST", "/api/chat"));
    assertAll(
        () -> assertTrue(a.sessionId().matches("ollama:[0-9a-f]{16}")),
        () -> assertTrue(!a.sessionId().equals(b.sessionId())),
        () -> assertTrue(a.historyAuthoritative()),
        () -> assertEquals("react:s1", c.sessionId()),
        () -> assertTrue(!c.historyAuthoritative()),
        () -> assertEquals("ollama:127.0.0.1", noUser.sessionId()));
  }

  @Test
  @DisplayName("no user message: no images, no history, and a fresh session off /api/chat")
  void noUserMessage() throws Exception {
    final ChatRequest r =
        service.decodeChat(
            mapper.readTree("{\"messages\":[]}"), new MockHttpServletRequest("POST", "/other"));
    assertAll(
        () -> assertEquals(List.of(), r.images()),
        () -> assertFalse(r.historyAuthoritative()),
        () -> assertNotNull(r.sessionId()));
  }

  @Test
  @DisplayName("the handshake stubs")
  void stubs() throws Exception {
    assertAll(
        () -> assertEquals("{}", service.handleMe().getBody().toString()),
        () -> assertEquals("{\"models\":[]}", service.handlePs().getBody().toString()),
        () ->
            assertTrue(
                service
                    .handleShow(mapper.readTree("{\"model\":\"x\"}"))
                    .getBody()
                    .path("details")
                    .path("families")
                    .isArray()));
  }

  @Test
  @DisplayName("a non-streamed chat carries the backend's token counts when it has them")
  void nonStreamCounts() throws Exception {
    final RecordingBackend counting = new RecordingBackend("ok");
    final OllamaService withCounts =
        new OllamaService(counting, new FormatAdapter("srv"), new SessionIdExtractor());
    final String body =
        "{\"model\":\"m\",\"stream\":false,\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
    final String without =
        new String(
            (byte[])
                ((org.springframework.http.ResponseEntity<?>)
                        withCounts.handleChat(
                            new ObjectMapper().readTree(body),
                            new MockHttpServletRequest("POST", "/api/chat"),
                            new org.springframework.mock.web.MockHttpServletResponse()))
                    .getBody(),
            java.nio.charset.StandardCharsets.UTF_8);
    counting.done = new net.blantz.protocol.backend.ChatEvent.Done(4, 30);
    final String with =
        new String(
            (byte[])
                ((org.springframework.http.ResponseEntity<?>)
                        withCounts.handleChat(
                            new ObjectMapper().readTree(body),
                            new MockHttpServletRequest("POST", "/api/chat"),
                            new org.springframework.mock.web.MockHttpServletResponse()))
                    .getBody(),
            java.nio.charset.StandardCharsets.UTF_8);
    assertAll(
        () -> assertFalse(without.contains("eval_count"), without),
        () -> assertTrue(with.contains("\"prompt_eval_count\":30"), with),
        () -> assertTrue(with.contains("\"eval_count\":4"), with));
  }

  @Test
  @DisplayName("the prompt's images come from the last user message, even when it is the first")
  void imagesOfLastUser() throws Exception {
    final ChatRequest only =
        service.decodeChat(
            mapper.readTree(
                "{\"messages\":[{\"role\":\"user\",\"content\":\"look\",\"images\":[\"i0\"]}]}"),
            new MockHttpServletRequest("POST", "/api/chat"));
    final ChatRequest answered =
        service.decodeChat(
            mapper.readTree(
                "{\"messages\":[{\"role\":\"user\",\"content\":\"look\",\"images\":[\"i1\"]},"
                    + "{\"role\":\"assistant\",\"content\":\"a cat\"}]}"),
            new MockHttpServletRequest("POST", "/api/chat"));
    assertAll(
        () -> assertEquals(List.of("i0"), only.images()),
        () -> assertEquals(List.of("i1"), answered.images()),
        () -> assertEquals(List.of(), answered.history()));
  }

  @Test
  @DisplayName("with the client's own session, earlier messages make the history authoritative")
  void headerSessionWithHistory() throws Exception {
    final MockHttpServletRequest withHeader = new MockHttpServletRequest("POST", "/api/chat");
    withHeader.addHeader("X-Session-Id", "s1");
    final ChatRequest r =
        service.decodeChat(
            mapper.readTree(
                "{\"messages\":[{\"role\":\"user\",\"content\":\"a\"},"
                    + "{\"role\":\"assistant\",\"content\":\"b\"},"
                    + "{\"role\":\"user\",\"content\":\"c\"}]}"),
            withHeader);
    assertTrue(r.historyAuthoritative());
  }

  @Test
  @DisplayName("the first user message, or null without one")
  void firstUserMessage() throws Exception {
    assertAll(
        () ->
            assertNull(
                OllamaService.firstUserMessage(
                    mapper.readTree("[{\"role\":\"system\",\"content\":\"s\"}]"))),
        () ->
            assertEquals(
                "a",
                OllamaService.firstUserMessage(
                    mapper.readTree("[{\"role\":\"user\",\"content\":\"a\"}]"))));
  }

  @Test
  @DisplayName("with a completion backend, only suffix or raw requests go to it")
  void generateRouting() throws Exception {
    final List<net.blantz.protocol.backend.CompletionRequest> completed =
        new java.util.ArrayList<>();
    final OllamaService withCompletions =
        new OllamaService(
            new RecordingBackend("chat"),
            java.util.Optional.of(
                (request, sink) -> {
                  completed.add(request);
                  sink.text("completion");
                }),
            java.util.Optional.empty(),
            new FormatAdapter("srv"),
            new SessionIdExtractor());
    final java.util.function.Function<String, String> generate =
        body -> {
          try {
            return ((org.springframework.http.ResponseEntity<?>)
                    withCompletions.handleGenerate(
                        mapper.readTree(body),
                        new org.springframework.mock.web.MockHttpServletResponse()))
                .getBody()
                .toString();
          } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
          }
        };
    assertAll(
        () ->
            assertTrue(
                generate.apply("{\"prompt\":\"p\",\"stream\":false}").contains("\"chat\""),
                "a plain prompt chats"),
        () ->
            assertTrue(
                generate
                    .apply("{\"prompt\":\"p\",\"raw\":true,\"stream\":false}")
                    .contains("\"completion\""),
                "raw completes"),
        () ->
            assertTrue(
                generate
                    .apply("{\"prompt\":\"p\",\"suffix\":\"s\",\"stream\":false}")
                    .contains("\"completion\""),
                "a suffix completes"),
        () -> assertEquals("s", completed.get(completed.size() - 1).suffix()));
  }

  @Test
  @DisplayName("without a completion backend a raw generate request chats")
  void rawWithoutCompletions() throws Exception {
    final Object r =
        service.handleGenerate(
            mapper.readTree("{\"prompt\":\"p\",\"raw\":true,\"stream\":false}"),
            new org.springframework.mock.web.MockHttpServletResponse());
    assertTrue(
        ((org.springframework.http.ResponseEntity<?>) r).getBody().toString().contains("\"ok\""));
  }
}
