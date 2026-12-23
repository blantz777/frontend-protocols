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
package net.blantz.protocol.golden;

import static net.blantz.protocol.golden.Transcript.assertGolden;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import net.blantz.protocol.backend.ChatTurn;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Golden wire transcripts for {@code POST /v1/chat/completions} and {@code GET /v1/models}. */
class OpenAiGoldenTest {

  private final GoldenFixture f = new GoldenFixture();

  private static MockHttpServletRequestBuilder chat(final String body) {
    return post("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON).content(body);
  }

  private static final String HELLO_STREAM =
      """
      {"model":"auto","stream":true,"messages":[{"role":"user","content":"Hello"}]}""";

  @Test
  void streamPlain() {
    f.fast("Hi", " there", "!");
    assertGolden("openai/stream-plain", f.mvc(), chat(HELLO_STREAM));
    assertEquals(List.of(List.of()), f.handedHistory, "a new conversation clears the session");
  }

  @Test
  void streamSpecialist() {
    f.category("rag", "Part one.", " Part two.");
    assertGolden(
        "openai/stream-specialist",
        f.mvc(),
        chat(
            """
            {"model":"rag","stream":true,"messages":[{"role":"user","content":"What is IDIC?"}]}"""));
  }

  @Test
  void streamToolMatch() {
    f.tool("get_weather_forecast").category(null, "It is sunny in Boston.");
    assertGolden(
        "openai/stream-tool",
        f.mvc(),
        chat(
            """
            {"model":"auto","stream":true,"messages":[{"role":"user","content":"what's the weather in Boston?"}]}"""));
  }

  @Test
  void streamHistoryHandOff() {
    f.fast("Summary.");
    assertGolden(
        "openai/stream-history",
        f.mvc(),
        chat(
            """
            {"model":"auto","stream":true,"messages":[
              {"role":"system","content":"You are X"},
              {"role":"user","content":"Tell me about JPA"},
              {"role":"assistant","content":"JPA is the Java Persistence API."},
              {"role":"user","content":"summarize that"}]}"""));
    assertEquals(
        List.of(
            List.of(
                new ChatTurn("user", "Tell me about JPA"),
                new ChatTurn("assistant", "JPA is the Java Persistence API."))),
        f.handedHistory);
    assertEquals(List.of("summarize that"), f.fastPrompts);
  }

  @Test
  void streamError() {
    f.fastFails(new IllegalStateException("Ollama returned HTTP 500"), "Par");
    assertGolden("openai/stream-error", f.mvc(), chat(HELLO_STREAM));
  }

  @Test
  void nonStreamPlain() {
    f.answer("Hello there.");
    assertGolden(
        "openai/nonstream-plain",
        f.mvc(),
        chat(
            """
            {"model":"auto","messages":[{"role":"user","content":"Hello"}]}"""));
  }

  @Test
  void nonStreamSpecialist() {
    f.answer("Here is the code.");
    assertGolden(
        "openai/nonstream-specialist",
        f.mvc(),
        chat(
            """
            {"model":"coder","stream":false,"messages":[{"role":"user","content":"Write a loop"}]}"""));
  }

  @Test
  void nonStreamToolMatch() {
    f.toolFor("what's the weather in Miami?\nwhat about Dallas?", "get_weather_forecast")
        .answer("Dallas is 80F.");
    assertGolden(
        "openai/nonstream-tool",
        f.mvc(),
        chat(
            """
            {"model":"auto","messages":[
              {"role":"user","content":"what's the weather in Miami?"},
              {"role":"assistant","content":"Miami is 85F."},
              {"role":"user","content":"what about Dallas?"}]}"""));
    assertEquals(List.of("what about Dallas?"), f.answeredPrompts, "the backend joins context");
    assertEquals(2, f.handedHistory.get(0).size());
  }

  @Test
  void nonStreamHistoryHandOff() {
    f.answer("Yes.");
    assertGolden(
        "openai/nonstream-history",
        f.mvc(),
        chat("""
                {"model":"auto","messages":[
                  {"role":"user","content":"Is Kirk a captain?"},
                  {"role":"assistant","content":"Yes, of the Enterprise."},
                  {"role":"user","content":"Really?"}]}""")
            .header("X-Session-Id", "abc"));
    assertEquals(
        List.of(
            List.of(
                new ChatTurn("user", "Is Kirk a captain?"),
                new ChatTurn("assistant", "Yes, of the Enterprise."))),
        f.handedHistory);
    assertEquals(List.of("react:abc"), f.sessions);
  }

  @Test
  void nonStreamError() {
    f.fails(new IllegalStateException("backend down"));
    assertGolden(
        "openai/nonstream-error",
        f.mvc(),
        chat(
            """
            {"model":"auto","messages":[{"role":"user","content":"Hello"}]}"""));
  }

  @Test
  void multimodalPassthrough() throws Exception {
    f.passthrough(new ObjectMapper().readTree("{\"id\":\"vision-1\",\"choices\":[]}"));
    assertGolden(
        "openai/passthrough",
        f.mvc(),
        chat(
            """
            {"model":"vision","messages":[{"role":"user","content":[
              {"type":"text","text":"What is this?"},
              {"type":"image_url","image_url":{"url":"data:image/png;base64,AAAA"}}]}]}"""));
  }

  @Test
  void modelList() {
    assertGolden("openai/models", f.mvc(), get("/v1/models"));
  }

  @Test
  @DisplayName("a stream without a model shows the backend's default")
  void streamDefaultModel() {
    f.fast("Hi");
    final String missing =
        Transcript.of(
            f.mvc(),
            chat("{\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"a\"}]}"));
    final String blank =
        Transcript.of(
            f.mvc(),
            chat(
                "{\"model\":\" \",\"stream\":true,"
                    + "\"messages\":[{\"role\":\"user\",\"content\":\"b\"}]}"));
    assertAll(
        () ->
            assertTrue(missing.contains("\"model\":\"" + GoldenFixture.FAST_MODEL + "\""), missing),
        () -> assertTrue(blank.contains("\"model\":\"" + GoldenFixture.FAST_MODEL + "\""), blank));
  }
}
