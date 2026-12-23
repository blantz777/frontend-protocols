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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import net.blantz.protocol.anthropic.AnthropicService;
import net.blantz.protocol.openai.OpenAiService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@ExtendWith(MockitoExtension.class)
@DisplayName("SharedController")
class SharedControllerTest {

  @Mock private AnthropicService anthropicService;
  @Mock private OpenAiService openAiService;

  // Lenient: listModels() reads two headers (anthropic-version then x-api-key); tests that stub
  // only one would otherwise trip Mockito's strict argument-mismatch check on the other.
  @Mock(strictness = Mock.Strictness.LENIENT)
  private HttpServletRequest request;

  private final ObjectMapper mapper = new ObjectMapper();
  private SharedController controller;

  private void inject(AnthropicService anthropic, OpenAiService openai) {
    controller = new SharedController(anthropic, openai);
  }

  private ResponseEntity<ObjectNode> anthropicModels() {
    ObjectNode body = mapper.createObjectNode();
    body.put("format", "anthropic");
    return ResponseEntity.ok(body);
  }

  private ResponseEntity<ObjectNode> openAiModels() {
    ObjectNode body = mapper.createObjectNode();
    body.put("format", "openai");
    return ResponseEntity.ok(body);
  }

  @Test
  @DisplayName("x-api-key present and Anthropic enabled: returns Anthropic catalogue")
  void apiKeyRoutesToAnthropic() throws Exception {
    inject(anthropicService, openAiService);
    when(request.getHeader("x-api-key")).thenReturn("sk-ant-123");
    when(anthropicService.handleListModels()).thenReturn(anthropicModels());

    ResponseEntity<?> result = controller.listModels(request);

    assertAll(
        () -> assertEquals(HttpStatus.OK, result.getStatusCode()),
        () -> verify(anthropicService).handleListModels(),
        () -> verify(openAiService, never()).handleListModels());
  }

  @Test
  @DisplayName("anthropic-version header (Claude Code, no x-api-key): returns Anthropic catalogue")
  void anthropicVersionRoutesToAnthropic() throws Exception {
    inject(anthropicService, openAiService);
    // Claude Code sends anthropic-version + Authorization: Bearer, but NOT x-api-key.
    when(request.getHeader("anthropic-version")).thenReturn("2023-06-01");
    when(anthropicService.handleListModels()).thenReturn(anthropicModels());

    ResponseEntity<?> result = controller.listModels(request);

    assertAll(
        () -> assertEquals(HttpStatus.OK, result.getStatusCode()),
        () -> assertEquals("anthropic", ((ObjectNode) result.getBody()).path("format").asText()),
        () -> verify(anthropicService).handleListModels(),
        () -> verify(openAiService, never()).handleListModels());
  }

  @Test
  @DisplayName("no x-api-key: returns OpenAI catalogue when OpenAI enabled")
  void noApiKeyRoutesToOpenAi() throws Exception {
    inject(anthropicService, openAiService);
    when(request.getHeader("x-api-key")).thenReturn(null);
    when(openAiService.handleListModels()).thenReturn(openAiModels());

    ResponseEntity<?> result = controller.listModels(request);

    assertAll(
        () -> assertEquals(HttpStatus.OK, result.getStatusCode()),
        () -> assertEquals("openai", ((ObjectNode) result.getBody()).path("format").asText()),
        () -> verify(openAiService).handleListModels(),
        () -> verify(anthropicService, never()).handleListModels());
  }

  @Test
  @DisplayName("x-api-key present but Anthropic disabled: falls back to OpenAI")
  void apiKeyButNoAnthropicFallsBackToOpenAi() throws Exception {
    inject(null, openAiService);
    when(request.getHeader("x-api-key")).thenReturn("sk-ant-123");
    when(openAiService.handleListModels()).thenReturn(openAiModels());

    ResponseEntity<?> result = controller.listModels(request);

    assertAll(
        () -> assertEquals(HttpStatus.OK, result.getStatusCode()),
        () -> verify(openAiService).handleListModels());
  }

  @Test
  @DisplayName("no x-api-key but only Anthropic enabled: falls back to Anthropic")
  void onlyAnthropicEnabledFallback() throws Exception {
    inject(anthropicService, null);
    when(request.getHeader("x-api-key")).thenReturn(null);
    when(anthropicService.handleListModels()).thenReturn(anthropicModels());

    ResponseEntity<?> result = controller.listModels(request);

    assertAll(
        () -> assertEquals(HttpStatus.OK, result.getStatusCode()),
        () -> assertEquals("anthropic", ((ObjectNode) result.getBody()).path("format").asText()),
        () -> verify(anthropicService).handleListModels());
  }

  @Test
  @DisplayName("neither service available: returns 404 Not Found")
  void neitherServiceReturnsNotFound() throws Exception {
    inject(null, null);
    when(request.getHeader("x-api-key")).thenReturn(null);

    ResponseEntity<?> result = controller.listModels(request);

    assertEquals(HttpStatus.NOT_FOUND, result.getStatusCode());
  }
}
