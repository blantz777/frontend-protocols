package com.lantz.protocol.ollama;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lantz.protocol.error.ProtocolErrorAdvice;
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
