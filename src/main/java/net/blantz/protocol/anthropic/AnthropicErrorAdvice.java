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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.blantz.protocol.error.ProtocolErrorAdvice;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Anthropic's error contract for {@link AnthropicController}: {@code {"type": "error", "error":
 * {"type", "message"}}} with 400 ({@code invalid_request_error}) for a request error (unreadable
 * body, unsupported content type, …) and 500 ({@code api_error}) for anything else. Errors after a
 * stream has started are written in-band by {@link AnthropicSseWriter} as an {@code error} event of
 * the same shape.
 */
@RestControllerAdvice(assignableTypes = AnthropicController.class)
@ConditionalOnBooleanProperty(name = "wire.enable.anthropic.controller")
public class AnthropicErrorAdvice extends ProtocolErrorAdvice {

  /** Creates the advice. */
  public AnthropicErrorAdvice() {
    super();
  }

  /**
   * The error body.
   *
   * @param mapper JSON mapper
   * @param type the Anthropic error type
   * @param message the message
   * @return the body
   */
  static ObjectNode error(final ObjectMapper mapper, final String type, final String message) {
    final ObjectNode root = mapper.createObjectNode().put("type", "error");
    root.putObject("error").put("type", type).put("message", message);
    return root;
  }

  @Override
  protected ObjectNode body(final HttpStatusCode status, final String message) {
    return error(
        mapper, status.is4xxClientError() ? "invalid_request_error" : "api_error", message);
  }
}
