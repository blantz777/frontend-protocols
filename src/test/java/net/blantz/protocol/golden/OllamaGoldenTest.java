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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Golden wire transcripts for the Ollama endpoints. */
class OllamaGoldenTest {

  private final GoldenFixture f = new GoldenFixture();

  private static MockHttpServletRequestBuilder chat(final String body) {
    return post("/api/chat").contentType(MediaType.APPLICATION_JSON).content(body);
  }

  private static MockHttpServletRequestBuilder generate(final String body) {
    return post("/api/generate").contentType(MediaType.APPLICATION_JSON).content(body);
  }

  private static String chatBody(final String model, final boolean stream, final String prompt) {
    return "{\"model\":\""
        + model
        + "\",\"stream\":"
        + stream
        + ",\"messages\":[{\"role\":\"user\",\"content\":\""
        + prompt
        + "\"}]}";
  }

  @Test
  void chatStreamFast() {
    f.fastModel(GoldenFixture.FAST_MODEL).fast("Hel", "lo");
    assertGolden("ollama/chat-stream-fast", f.mvc(), chat(chatBody("fast", true, "Hi")));
  }

  @Test
  void chatStreamSpecialist() {
    f.category("rag", "A", "B");
    assertGolden(
        "ollama/chat-stream-specialist", f.mvc(), chat(chatBody("rag", true, "What is IDIC?")));
  }

  @Test
  void chatStreamTool() {
    f.tool("review_directory").progress("Reviewing 1 of 2...").category(null, "Looks good.");
    assertGolden(
        "ollama/chat-stream-tool", f.mvc(), chat(chatBody("auto", true, "review directory ./src")));
  }

  @Test
  void chatStreamToolError() {
    f.tool("review_directory").fails(new IllegalStateException("boom"));
    assertGolden(
        "ollama/chat-stream-tool-error",
        f.mvc(),
        chat(chatBody("auto", true, "review directory ./src")));
  }

  @Test
  void chatStreamKnownModel() {
    f.knownModel().answer("From llama.");
    assertGolden(
        "ollama/chat-stream-known-model", f.mvc(), chat(chatBody("llama3:70b", true, "Hi")));
  }

  @Test
  void chatStreamFallback() {
    f.fallback("brainiac").answer("Brainy answer.");
    assertGolden("ollama/chat-stream-fallback", f.mvc(), chat(chatBody("default", true, "Hi")));
  }

  @Test
  void chatNonStream() {
    f.answer("Done answer.");
    assertGolden("ollama/chat-nonstream", f.mvc(), chat(chatBody("auto", false, "Hi")));
  }

  @Test
  void chatStreamError() {
    f.fastModel(GoldenFixture.FAST_MODEL).fastFails(new IllegalStateException("down"), "Hel");
    assertGolden("ollama/chat-stream-error", f.mvc(), chat(chatBody("fast", true, "Hi")));
  }

  @Test
  void generateStream() {
    f.fast("Rayleigh", " scattering.");
    assertGolden(
        "ollama/generate-stream",
        f.mvc(),
        generate(
            """
            {"model":"fast","prompt":"Why is the sky blue?"}"""));
  }

  @Test
  void generateStreamToolPrompt() {
    f.fast("Sunny.");
    assertGolden(
        "ollama/generate-stream-tool",
        f.mvc(),
        generate(
            """
            {"model":"fast","prompt":"what's the weather in Boston?"}"""));
  }

  @Test
  void generateNonStream() {
    f.answer("Because.");
    assertGolden(
        "ollama/generate-nonstream",
        f.mvc(),
        generate(
            """
            {"model":"fast","prompt":"Why?","stream":false}"""));
  }

  @Test
  void tags() {
    assertGolden("ollama/tags", f.mvc(), get("/api/tags"));
  }

  @Test
  void version() {
    assertGolden("ollama/version", f.mvc(), get("/api/version"));
  }
}
