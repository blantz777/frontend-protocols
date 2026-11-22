package com.lantz.protocol.ollama;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lantz.protocol.backend.ChatRequest;
import com.lantz.protocol.backend.ChatTurn;
import com.lantz.protocol.testutil.RecordingBackend;
import com.lantz.protocol.utils.FormatAdapter;
import com.lantz.protocol.utils.SessionIdExtractor;
import java.util.List;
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
        () -> assertEquals("ollama:127.0.0.1", r.sessionId()));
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
    counting.done = new com.lantz.protocol.backend.ChatEvent.Done(4, 30);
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
}
