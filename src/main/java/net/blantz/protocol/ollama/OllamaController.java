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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Ollama API endpoints — delegates all logic to {@link OllamaService}.
 *
 * <p>Endpoints ───────── HEAD / — connectivity check (Ollama CLI verifies server before any call)
 * GET / — returns "Ollama is running" (text/plain, whatever the Accept header) POST /api/chat —
 * streaming chat (NDJSON) POST /api/generate — streaming generation (NDJSON) GET /api/tags — model
 * list GET /api/version — server version GET /api/ps — running models (empty list) POST /api/show —
 * model metadata POST /api/me — user/auth (returns empty object)
 */
@RestController
@ConditionalOnBooleanProperty(name = "wire.enable.ollama.controller")
public class OllamaController {

  private final OllamaService service;

  /**
   * Creates an {@code OllamaController} backed by the given service.
   *
   * @param service the service that handles all Ollama protocol logic
   */
  public OllamaController(final OllamaService service) {
    this.service = service;
  }

  /**
   * Connectivity check — Ollama CLI calls this before any operation.
   *
   * @return 200 OK with no body
   */
  @RequestMapping(value = "/", method = RequestMethod.HEAD)
  public ResponseEntity<Void> healthHead() {
    return ResponseEntity.ok().build();
  }

  /**
   * Returns the "Ollama is running" text used by the CLI to detect a live server.
   *
   * <p>Like real Ollama, it answers in plain text whatever the {@code Accept} header asks for. The
   * content type is set on the response rather than declared with {@code produces}, so a client
   * sending {@code Accept: application/json} gets the text instead of a 406.
   *
   * @return plain-text health string
   */
  @GetMapping("/")
  public ResponseEntity<String> health() {
    return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body("Ollama is running");
  }

  /**
   * Handles {@code POST /api/chat} — streaming chat (NDJSON).
   *
   * @param body the request body
   * @param req the HTTP request
   * @param res the HTTP response
   * @return NDJSON stream or non-streaming response
   */
  @PostMapping(value = "/api/chat", consumes = MediaType.APPLICATION_JSON_VALUE)
  public Object chat(
      @RequestBody final JsonNode body,
      final HttpServletRequest req,
      final HttpServletResponse res) {
    return service.handleChat(body, req, res);
  }

  /**
   * Handles {@code POST /api/generate} — text generation (NDJSON).
   *
   * @param body the request body
   * @param res the HTTP response
   * @return NDJSON stream or non-streaming response
   */
  @PostMapping(value = "/api/generate", consumes = MediaType.APPLICATION_JSON_VALUE)
  public Object generate(@RequestBody final JsonNode body, final HttpServletResponse res) {
    return service.handleGenerate(body, res);
  }

  /**
   * Handles {@code POST /api/embed} — embeddings for one or more inputs.
   *
   * @param body the request body
   * @return the embeddings
   */
  @PostMapping(value = "/api/embed", consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<ObjectNode> embed(@RequestBody final JsonNode body) {
    return service.handleEmbed(body);
  }

  /**
   * Handles the older {@code POST /api/embeddings} — one embedding.
   *
   * @param body the request body
   * @return the embedding
   */
  @PostMapping(value = "/api/embeddings", consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<ObjectNode> embeddings(@RequestBody final JsonNode body) {
    return service.handleEmbeddings(body);
  }

  /**
   * Handles {@code GET /api/tags} — returns the model catalogue.
   *
   * @return the model list response
   */
  @GetMapping(value = "/api/tags", produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<ObjectNode> modelTags() {
    return service.handleModelTags();
  }

  /**
   * Handles {@code GET /api/version} — returns the server version.
   *
   * @return the version response
   */
  @GetMapping(value = "/api/version", produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<ObjectNode> version() {
    return service.handleVersion();
  }

  /**
   * Handles {@code GET /api/ps} — returns the (empty) running-model list.
   *
   * @return the ps response
   */
  @GetMapping(value = "/api/ps", produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<ObjectNode> ps() {
    return service.handlePs();
  }

  /**
   * Handles {@code POST /api/show} — returns model metadata.
   *
   * @param body the request body containing the model name
   * @return the model metadata response
   */
  @PostMapping(
      value = "/api/show",
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<ObjectNode> show(@RequestBody final JsonNode body) {
    return service.handleShow(body);
  }

  /**
   * Handles {@code POST /api/me} — returns empty user/auth object.
   *
   * @return an empty JSON object
   */
  @PostMapping(value = "/api/me", produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<ObjectNode> me() {
    return service.handleMe();
  }
}
