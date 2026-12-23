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
package net.blantz.protocol.anthropic;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

/**
 * Anthropic Messages API endpoint — delegates all logic to {@link AnthropicService}.
 *
 * <p>Endpoints ───────── POST /v1/messages — used by Claude Code (stream:true) and compatible
 * clients
 */
@RestController
@ConditionalOnBooleanProperty(name = "wire.enable.anthropic.controller")
public class AnthropicController {

  private final AnthropicService service;

  /**
   * Creates an {@code AnthropicController} backed by the given service.
   *
   * @param service the service that handles all Anthropic protocol logic
   */
  public AnthropicController(final AnthropicService service) {
    this.service = service;
  }

  /**
   * Handles {@code POST /v1/messages} — delegates entirely to {@link AnthropicService}.
   *
   * @param body the parsed Anthropic messages request body
   * @param req the raw HTTP request (used for session ID and API-key extraction)
   * @return a {@link org.springframework.http.ResponseEntity} for non-streaming requests, or an
   *     {@link org.springframework.web.servlet.mvc.method.annotation.SseEmitter} for streaming
   *     ({@code "stream":true}) requests
   */
  @PostMapping(value = "/v1/messages", consumes = MediaType.APPLICATION_JSON_VALUE)
  public Object messages(@RequestBody final JsonNode body, final HttpServletRequest req) {
    return service.handleMessages(body, req);
  }

  /**
   * Handles {@code POST /v1/messages/count_tokens} — returns an approximate input-token count.
   * Claude Code calls this for context-window management.
   *
   * @param body the parsed Anthropic request body (same shape as {@code /v1/messages})
   * @return a {@code 200 OK} response of the form {@code {"input_tokens": N}}
   */
  @PostMapping(value = "/v1/messages/count_tokens", consumes = MediaType.APPLICATION_JSON_VALUE)
  public Object countTokens(@RequestBody final JsonNode body) {
    return service.countTokens(body);
  }
}
