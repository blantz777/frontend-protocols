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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * OpenAI completions and embeddings endpoints — delegates to {@link OpenAiCompletionsService}.
 *
 * <p>{@code POST /v1/completions} — code autocomplete (Continue.dev, Tabby-style clients, editor
 * plugins); {@code POST /v1/embeddings} — vectors for client-side search and RAG.
 */
@RestController
@ConditionalOnBooleanProperty(name = "wire.enable.openai.controller")
public class OpenAiCompletionsController {

  private final OpenAiCompletionsService service;

  /**
   * Creates the controller.
   *
   * @param service the service
   */
  public OpenAiCompletionsController(final OpenAiCompletionsService service) {
    this.service = service;
  }

  /**
   * Handles {@code POST /v1/completions}.
   *
   * @param body the request body
   * @return streaming SSE or the {@code text_completion} body
   */
  @PostMapping(value = "/v1/completions", consumes = MediaType.APPLICATION_JSON_VALUE)
  public Object completions(@RequestBody final JsonNode body) {
    return service.handleCompletions(body);
  }

  /**
   * Handles {@code POST /v1/embeddings}.
   *
   * @param body the request body
   * @return the embeddings
   */
  @PostMapping(value = "/v1/embeddings", consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<ObjectNode> embeddings(@RequestBody final JsonNode body) {
    return service.handleEmbeddings(body);
  }
}
