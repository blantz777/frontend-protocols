package com.lantz.protocol.gemini;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lantz.protocol.error.ProtocolErrorAdvice;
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
