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
package net.blantz.protocol.error;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.blantz.protocol.backend.PromptTooLongException;
import net.blantz.protocol.stream.EventWriter;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * The error contract every protocol shares: a failure before the response is committed becomes the
 * protocol's error body ({@link #body}) with the right status — Spring MVC's own exceptions keep
 * theirs (an unreadable body is 400, an unsupported content type 415, …) and anything else is 500.
 * A failure after a stream has started is written in-band by the protocol's stream writer instead;
 * a committed response is left alone.
 */
public abstract class ProtocolErrorAdvice extends ResponseEntityExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(ProtocolErrorAdvice.class);

  /** JSON mapper for the error bodies. */
  protected final ObjectMapper mapper = new ObjectMapper();

  /** Creates the advice. */
  protected ProtocolErrorAdvice() {
    super();
  }

  /**
   * The protocol's error body.
   *
   * @param status the HTTP status
   * @param message the message
   * @return the body
   */
  protected abstract ObjectNode body(HttpStatusCode status, String message);

  /**
   * A conversation longer than the model's context window: a request error, so a client such as
   * Claude Code compacts and retries rather than retrying as is.
   *
   * @param e the failure
   * @param request the request
   * @return 400 with the protocol's error body, or {@code null} when the response is committed
   */
  @ExceptionHandler(PromptTooLongException.class)
  public @Nullable ResponseEntity<Object> tooLong(
      final PromptTooLongException e, final WebRequest request) {
    log.info("Prompt too long: {}", e.getMessage());
    return handleExceptionInternal(e, null, new HttpHeaders(), HttpStatus.BAD_REQUEST, request);
  }

  /**
   * Any failure Spring MVC has no status for.
   *
   * @param e the failure
   * @param request the request
   * @return 500 with the protocol's error body, or {@code null} when the response is committed
   */
  @ExceptionHandler(Exception.class)
  public @Nullable ResponseEntity<Object> failed(final Exception e, final WebRequest request) {
    log.warn("Request failed: {}", e.toString(), e);
    return handleExceptionInternal(
        e, null, new HttpHeaders(), HttpStatus.INTERNAL_SERVER_ERROR, request);
  }

  @Override
  protected @Nullable ResponseEntity<Object> handleExceptionInternal(
      final Exception ex,
      final @Nullable Object body,
      final HttpHeaders headers,
      final HttpStatusCode statusCode,
      final WebRequest request) {
    if (request instanceof ServletWebRequest swr
        && swr.getResponse() != null
        && swr.getResponse().isCommitted()) {
      return null;
    }
    return ResponseEntity.status(statusCode)
        .headers(headers)
        .contentType(MediaType.APPLICATION_JSON)
        .body(body(statusCode, message(ex)));
  }

  /** A {@link ResponseStatusException}'s reason on its own, else the failure's message. */
  private static String message(final Exception ex) {
    return ex instanceof ResponseStatusException rse && rse.getReason() != null
        ? rse.getReason()
        : EventWriter.messageOf(ex);
  }
}
