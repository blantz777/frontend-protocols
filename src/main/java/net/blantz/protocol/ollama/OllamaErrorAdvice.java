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

import com.fasterxml.jackson.databind.node.ObjectNode;
import net.blantz.protocol.error.ProtocolErrorAdvice;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Ollama's error contract for {@link OllamaController}: {@code {"error": "…"}} with a 4xx for a
 * request error and 500 for anything else. Errors after a stream has started are written in-band by
 * {@link NdjsonWriter} as the same object on its own line.
 */
@RestControllerAdvice(assignableTypes = OllamaController.class)
@ConditionalOnBooleanProperty(name = "wire.enable.ollama.controller")
public class OllamaErrorAdvice extends ProtocolErrorAdvice {

  /** Creates the advice. */
  public OllamaErrorAdvice() {
    super();
  }

  @Override
  protected ObjectNode body(final HttpStatusCode status, final String message) {
    return mapper.createObjectNode().put("error", message);
  }
}
