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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@ExtendWith(MockitoExtension.class)
@DisplayName("OllamaController")
class OllamaControllerTest {

  @Mock private OllamaService service;
  @Mock private HttpServletRequest request;
  @Mock private HttpServletResponse response;
  private OllamaController controller;
  private final ObjectMapper mapper = new ObjectMapper();

  @BeforeEach
  void setUp() {
    controller = new OllamaController(service);
  }

  @Test
  @DisplayName("HEAD / returns 200 OK")
  void healthHead() {
    ResponseEntity<Void> r = controller.healthHead();
    assertEquals(HttpStatus.OK, r.getStatusCode());
  }

  @Test
  @DisplayName("GET / returns 'Ollama is running'")
  void health() {
    ResponseEntity<String> r = controller.health();
    assertAll(
        () -> assertEquals(HttpStatus.OK, r.getStatusCode()),
        () -> assertEquals(MediaType.TEXT_PLAIN, r.getHeaders().getContentType()),
        () -> assertEquals("Ollama is running", r.getBody()));
  }

  @Test
  @DisplayName("GET / answers plain text even when the client asks for JSON (no 406)")
  void healthIgnoresAccept() throws Exception {
    MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();
    mvc.perform(get("/").accept(MediaType.APPLICATION_JSON))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
        .andExpect(content().string("Ollama is running"));
  }

  @Test
  @DisplayName("POST /api/chat delegates to OllamaService")
  void chat() {
    ObjectNode body = mapper.createObjectNode().put("model", "auto");
    Object expected = "streamed";
    when(service.handleChat(any(), any(), any())).thenReturn(expected);
    Object result = controller.chat(body, request, response);
    assertAll(
        () -> assertSame(expected, result),
        () -> verify(service).handleChat(body, request, response));
  }

  @Test
  @DisplayName("POST /api/generate delegates to OllamaService")
  void generate() {
    ObjectNode body = mapper.createObjectNode().put("model", "auto");
    Object expected = "generated";
    when(service.handleGenerate(any(), any())).thenReturn(expected);
    Object result = controller.generate(body, response);
    assertAll(
        () -> assertSame(expected, result), () -> verify(service).handleGenerate(body, response));
  }

  @Test
  @DisplayName("GET /api/tags delegates to OllamaService")
  void modelTags() {
    ObjectNode node = mapper.createObjectNode();
    when(service.handleModelTags()).thenReturn(ResponseEntity.ok(node));
    ResponseEntity<ObjectNode> result = controller.modelTags();
    assertAll(() -> assertSame(node, result.getBody()), () -> verify(service).handleModelTags());
  }

  @Test
  @DisplayName("GET /api/version delegates to OllamaService")
  void version() {
    ObjectNode node = mapper.createObjectNode().put("version", "0.0.1");
    when(service.handleVersion()).thenReturn(ResponseEntity.ok(node));
    ResponseEntity<ObjectNode> result = controller.version();
    assertAll(() -> assertSame(node, result.getBody()), () -> verify(service).handleVersion());
  }

  @Test
  @DisplayName("GET /api/ps delegates to OllamaService")
  void ps() {
    ObjectNode node = mapper.createObjectNode();
    when(service.handlePs()).thenReturn(ResponseEntity.ok(node));
    ResponseEntity<ObjectNode> result = controller.ps();
    assertAll(() -> assertSame(node, result.getBody()), () -> verify(service).handlePs());
  }

  @Test
  @DisplayName("POST /api/show delegates to OllamaService")
  void show() {
    ObjectNode body = mapper.createObjectNode().put("model", "auto");
    ObjectNode response = mapper.createObjectNode().put("modelfile", "");
    when(service.handleShow(any())).thenReturn(ResponseEntity.ok(response));
    ResponseEntity<ObjectNode> result = controller.show(body);
    assertAll(() -> assertSame(response, result.getBody()), () -> verify(service).handleShow(body));
  }

  @Test
  @DisplayName("POST /api/me delegates to OllamaService")
  void me() {
    ObjectNode node = mapper.createObjectNode();
    when(service.handleMe()).thenReturn(ResponseEntity.ok(node));
    ResponseEntity<ObjectNode> result = controller.me();
    assertAll(() -> assertSame(node, result.getBody()), () -> verify(service).handleMe());
  }
}
