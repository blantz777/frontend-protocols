package com.lantz.protocol.openai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lantz.protocol.error.ProtocolErrorAdvice;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * OpenAI's error contract for {@link OpenAiController} and {@link OpenAiCompletionsController}:
 * {@code {"error": {"message", "type", "param", "code"}}} with 400 ({@code invalid_request_error})
 * for a request error (unreadable body, unsupported content type, …) and 500 ({@code server_error})
 * for anything else. Errors after a stream has started are written in-band by {@link
 * OpenAiSseWriter} in the same shape.
 */
@RestControllerAdvice(assignableTypes = {OpenAiController.class, OpenAiCompletionsController.class})
@ConditionalOnBooleanProperty(name = "wire.enable.openai.controller")
public class OpenAiErrorAdvice extends ProtocolErrorAdvice {

  /** Creates the advice. */
  public OpenAiErrorAdvice() {
    super();
  }

  /**
   * The {@code error} object.
   *
   * @param mapper JSON mapper
   * @param message the message
   * @param type the OpenAI error type
   * @return the object
   */
  static ObjectNode error(final ObjectMapper mapper, final String message, final String type) {
    final ObjectNode error = mapper.createObjectNode().put("message", message).put("type", type);
    error.putNull("param").putNull("code");
    return error;
  }

  @Override
  protected ObjectNode body(final HttpStatusCode status, final String message) {
    final ObjectNode root = mapper.createObjectNode();
    root.set(
        "error",
        error(
            mapper, message, status.is4xxClientError() ? "invalid_request_error" : "server_error"));
    return root;
  }
}
