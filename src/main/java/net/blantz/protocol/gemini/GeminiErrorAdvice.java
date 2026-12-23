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
package net.blantz.protocol.gemini;

import com.fasterxml.jackson.databind.node.ObjectNode;
import net.blantz.protocol.error.ProtocolErrorAdvice;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Gemini's error contract for {@link GeminiController}: {@code {"error": {"code", "message",
 * "status"}}} with 400 ({@code INVALID_ARGUMENT}) for a request error (unreadable body, unsupported
 * content type, …) and 500 ({@code INTERNAL}) for anything else. Gemini answers are written only
 * once complete, so every failure gets this shape — the streaming endpoint included.
 */
@RestControllerAdvice(assignableTypes = GeminiController.class)
@ConditionalOnBooleanProperty(name = "wire.enable.gemini.controller")
public class GeminiErrorAdvice extends ProtocolErrorAdvice {

  /** Creates the advice. */
  public GeminiErrorAdvice() {
    super();
  }

  @Override
  protected ObjectNode body(final HttpStatusCode status, final String message) {
    final ObjectNode root = mapper.createObjectNode();
    root.putObject("error")
        .put("code", status.value())
        .put("message", message)
        .put("status", status.is4xxClientError() ? "INVALID_ARGUMENT" : "INTERNAL");
    return root;
  }
}
