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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.List;
import net.blantz.protocol.backend.CompletionRequest;
import net.blantz.protocol.backend.Protocol;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Golden wire transcripts for code autocomplete (OpenAI {@code /v1/completions}, Ollama {@code
 * /api/generate} with a suffix) and embeddings (OpenAI {@code /v1/embeddings}, Ollama {@code
 * /api/embed} and {@code /api/embeddings}).
 */
class CompletionsGoldenTest {

  private static final String FIM =
      """
      {"model":"autocomplete","prompt":"int add(int a, int b) {\\n  return ","suffix":";\\n}",
       "max_tokens":32,"temperature":0.1,"stop":["\\n\\n"],"stream":%s}""";

  private final GoldenFixture f = new GoldenFixture();

  private static MockHttpServletRequestBuilder json(final String path, final String body) {
    return post(path).contentType(MediaType.APPLICATION_JSON).content(body);
  }

  @Test
  void openAiCompletionStream() {
    f.completion(3, "a ", "+ ", "b");
    assertGolden(
        "openai/completions-stream", f.mvc(), json("/v1/completions", FIM.formatted(true)));
    final CompletionRequest r = f.completionRequests.get(0);
    assertAll(
        () -> assertEquals(Protocol.OPENAI, r.protocol()),
        () -> assertEquals("int add(int a, int b) {\n  return ", r.prompt()),
        () -> assertEquals(";\n}", r.suffix()),
        () -> assertEquals(32, r.maxTokens()),
        () -> assertEquals(0.1, r.temperature()),
        () -> assertEquals(List.of("\n\n"), r.stop()),
        () -> assertFalse(r.raw()));
  }

  @Test
  void openAiCompletionWhole() {
    f.completion(null, "a + b");
    assertGolden(
        "openai/completions-whole", f.mvc(), json("/v1/completions", FIM.formatted(false)));
  }

  @Test
  void openAiCompletionHitsTheTokenBudget() {
    f.completion(32, "a + b + c");
    assertGolden(
        "openai/completions-length", f.mvc(), json("/v1/completions", FIM.formatted(true)));
  }

  @Test
  void openAiCompletionPromptArrayAndDefaults() {
    f.completion(1, "x");
    assertGolden(
        "openai/completions-prompt-array",
        f.mvc(),
        json("/v1/completions", "{\"prompt\":[\"say \"],\"stop\":\"\\n\",\"suffix\":null}"));
    final CompletionRequest r = f.completionRequests.get(0);
    assertAll(
        () -> assertEquals("say ", r.prompt()),
        () -> assertNull(r.suffix()),
        () -> assertNull(r.maxTokens()),
        () -> assertNull(r.temperature()),
        () -> assertEquals(List.of("\n"), r.stop()));
  }

  @Test
  void openAiCompletionFails() {
    f.completion(null).fails(new IllegalStateException("model unloaded"));
    assertGolden(
        "openai/completions-stream-error", f.mvc(), json("/v1/completions", FIM.formatted(true)));
  }

  @Test
  void openAiCompletionWithoutBackend() {
    assertGolden(
        "openai/completions-no-backend", f.mvc(), json("/v1/completions", FIM.formatted(false)));
  }

  @Test
  void openAiEmbeddingsFloat() {
    f.embeddings(new float[] {0.5f, -0.25f}, new float[] {1f, 0f});
    assertGolden(
        "openai/embeddings-float",
        f.mvc(),
        json("/v1/embeddings", "{\"model\":\"text-embedding-3-small\",\"input\":[\"a\",\"b\"]}"));
    assertEquals(List.of(List.of("a", "b")), f.embedded);
  }

  @Test
  void openAiEmbeddingsBase64() {
    f.embeddings(new float[] {0.5f, -0.25f});
    assertGolden(
        "openai/embeddings-base64",
        f.mvc(),
        json("/v1/embeddings", "{\"input\":\"a\",\"encoding_format\":\"base64\"}"));
  }

  @Test
  void openAiEmbeddingsBadInput() {
    f.embeddings(new float[] {1f});
    assertGolden(
        "openai/embeddings-token-input", f.mvc(), json("/v1/embeddings", "{\"input\":[[1,2,3]]}"));
    assertGolden("openai/embeddings-empty-input", f.mvc(), json("/v1/embeddings", "{}"));
    assertTrue(f.embedded.isEmpty());
  }

  @Test
  void openAiEmbeddingsWithoutBackend() {
    assertGolden(
        "openai/embeddings-no-backend", f.mvc(), json("/v1/embeddings", "{\"input\":\"a\"}"));
  }

  @Test
  void ollamaFimStream() {
    f.completion(2, "a + ", "b");
    assertGolden(
        "ollama/generate-fim-stream",
        f.mvc(),
        json(
            "/api/generate",
            """
            {"model":"autocomplete","prompt":"return ","suffix":";",
             "options":{"num_predict":16,"temperature":0,"stop":["\\n"]}}"""));
    final CompletionRequest r = f.completionRequests.get(0);
    assertAll(
        () -> assertEquals(Protocol.OLLAMA, r.protocol()),
        () -> assertEquals(";", r.suffix()),
        () -> assertEquals(16, r.maxTokens()),
        () -> assertEquals(0.0, r.temperature()),
        () -> assertEquals(List.of("\n"), r.stop()),
        () -> assertTrue(r.stream()));
  }

  @Test
  void ollamaRawWhole() {
    f.completion(null, "a + b");
    assertGolden(
        "ollama/generate-raw-whole",
        f.mvc(),
        json(
            "/api/generate",
            "{\"model\":\"m\",\"prompt\":\"<|fim_prefix|>x<|fim_middle|>\",\"raw\":true,"
                + "\"stream\":false,\"suffix\":null}"));
    final CompletionRequest r = f.completionRequests.get(0);
    assertAll(
        () -> assertTrue(r.raw()),
        () -> assertNull(r.suffix()),
        () -> assertNull(r.maxTokens()),
        () -> assertTrue(r.stop().isEmpty()));
  }

  @Test
  void ollamaGenerateWithoutSuffixStillChats() {
    f.completion(1, "never").answer("chat");
    assertGolden(
        "ollama/generate-plain-with-completions",
        f.mvc(),
        json("/api/generate", "{\"model\":\"m\",\"prompt\":\"hi\",\"stream\":false}"));
    assertTrue(f.completionRequests.isEmpty());
  }

  @Test
  void ollamaEmbed() {
    f.embeddings(new float[] {0.5f}, new float[] {0.25f});
    assertGolden(
        "ollama/embed", f.mvc(), json("/api/embed", "{\"model\":\"m\",\"input\":[\"a\",\"b\"]}"));
    assertGolden(
        "ollama/embed-string", f.mvc(), json("/api/embed", "{\"model\":\"m\",\"input\":\"a\"}"));
    assertGolden("ollama/embed-empty", f.mvc(), json("/api/embed", "{\"input\":[]}"));
  }

  @Test
  void ollamaLegacyEmbeddings() {
    f.embeddings(new float[] {0.5f, 0.75f});
    assertGolden(
        "ollama/embeddings-legacy",
        f.mvc(),
        json("/api/embeddings", "{\"model\":\"m\",\"prompt\":\"a\"}"));
    assertGolden("ollama/embeddings-legacy-empty", f.mvc(), json("/api/embeddings", "{}"));
  }

  @Test
  void ollamaEmbedWithoutBackend() {
    assertGolden("ollama/embed-no-backend", f.mvc(), json("/api/embed", "{\"input\":\"a\"}"));
  }
}
