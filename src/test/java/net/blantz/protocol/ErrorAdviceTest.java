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
package net.blantz.protocol;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import net.blantz.protocol.anthropic.AnthropicErrorAdvice;
import net.blantz.protocol.error.ProtocolErrorAdvice;
import net.blantz.protocol.gemini.GeminiErrorAdvice;
import net.blantz.protocol.ollama.OllamaErrorAdvice;
import net.blantz.protocol.openai.OpenAiErrorAdvice;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.ServletWebRequest;

/** Each protocol's error contract: a request error keeps its 4xx, anything else is 500. */
@DisplayName("Error advice")
class ErrorAdviceTest {

  private final HttpMessageNotReadableException unreadable =
      new HttpMessageNotReadableException("bad json", new MockHttpInputMessage(new byte[0]));
  private final IllegalStateException failure = new IllegalStateException("down");
  private final MockHttpServletResponse response = new MockHttpServletResponse();
  private final ServletWebRequest request =
      new ServletWebRequest(new MockHttpServletRequest(), response);

  private String badRequest(final ProtocolErrorAdvice advice) throws Exception {
    final ResponseEntity<Object> r = advice.handleException(unreadable, request);
    assertEquals(400, r.getStatusCode().value());
    return r.getBody().toString();
  }

  private String failed(final ProtocolErrorAdvice advice) {
    final ResponseEntity<Object> r = advice.failed(failure, request);
    assertEquals(500, r.getStatusCode().value());
    return r.getBody().toString();
  }

  @Test
  @DisplayName("OpenAI: {error: {message, type, param, code}}")
  void openAi() throws Exception {
    final OpenAiErrorAdvice advice = new OpenAiErrorAdvice();
    assertAll(
        () ->
            assertEquals(
                "{\"error\":{\"message\":\"bad json\",\"type\":\"invalid_request_error\","
                    + "\"param\":null,\"code\":null}}",
                badRequest(advice)),
        () ->
            assertEquals(
                "{\"error\":{\"message\":\"down\",\"type\":\"server_error\","
                    + "\"param\":null,\"code\":null}}",
                failed(advice)));
  }

  @Test
  @DisplayName("Anthropic: {type: error, error: {type, message}}")
  void anthropic() throws Exception {
    final AnthropicErrorAdvice advice = new AnthropicErrorAdvice();
    assertAll(
        () ->
            assertEquals(
                "{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\","
                    + "\"message\":\"bad json\"}}",
                badRequest(advice)),
        () ->
            assertEquals(
                "{\"type\":\"error\",\"error\":{\"type\":\"api_error\",\"message\":\"down\"}}",
                failed(advice)));
  }

  @Test
  @DisplayName("Ollama: {error: message}")
  void ollama() throws Exception {
    final OllamaErrorAdvice advice = new OllamaErrorAdvice();
    assertAll(
        () -> assertEquals("{\"error\":\"bad json\"}", badRequest(advice)),
        () -> assertEquals("{\"error\":\"down\"}", failed(advice)));
  }

  @Test
  @DisplayName("Gemini: {error: {code, message, status}}")
  void gemini() throws Exception {
    final GeminiErrorAdvice advice = new GeminiErrorAdvice();
    assertAll(
        () ->
            assertEquals(
                "{\"error\":{\"code\":400,\"message\":\"bad json\",\"status\":\"INVALID_ARGUMENT\"}}",
                badRequest(advice)),
        () ->
            assertEquals(
                "{\"error\":{\"code\":500,\"message\":\"down\",\"status\":\"INTERNAL\"}}",
                failed(advice)));
  }

  @Test
  @DisplayName("a committed response (a stream already started) is left alone")
  void committed() throws Exception {
    response.setCommitted(true);
    assertNull(new OllamaErrorAdvice().failed(failure, request));
  }

  @Test
  @DisplayName("a request without a servlet response still gets the body")
  void noServletResponse() {
    final ResponseEntity<Object> r =
        new OllamaErrorAdvice()
            .failed(failure, new ServletWebRequest(new MockHttpServletRequest()));
    assertEquals(500, r.getStatusCode().value());
  }

  @Test
  @DisplayName(
      "a status exception without a reason reports its message; no response is not committed")
  void statusWithoutReasonAndNoResponse() throws Exception {
    final OpenAiErrorAdvice advice = new OpenAiErrorAdvice();
    final ResponseEntity<Object> notFound =
        advice.handleException(
            new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.NOT_FOUND),
            request);
    final ResponseEntity<Object> bare =
        advice.failed(failure, new ServletWebRequest(new MockHttpServletRequest()));
    assertAll(
        () -> assertEquals(404, notFound.getStatusCode().value()),
        () ->
            assertEquals(
                "404 NOT_FOUND",
                ((com.fasterxml.jackson.databind.JsonNode) notFound.getBody())
                    .at("/error/message")
                    .asText()),
        () -> assertEquals(500, bare.getStatusCode().value()));
  }

  @Test
  @DisplayName("a request that is not a servlet request still gets the error body")
  void nonServletRequest() {
    final ResponseEntity<Object> r =
        new OpenAiErrorAdvice()
            .failed(
                failure,
                org.mockito.Mockito.mock(org.springframework.web.context.request.WebRequest.class));
    assertEquals(500, r.getStatusCode().value());
  }
}
