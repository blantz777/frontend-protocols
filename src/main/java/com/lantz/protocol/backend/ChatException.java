package com.lantz.protocol.backend;

/**
 * A chat that failed: the backend reported a {@link ChatEvent.Error}, or emitted an event the
 * request cannot carry. The protocol's error handler turns it into that protocol's error shape.
 */
public class ChatException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param message the message shown to the client
   */
  public ChatException(final String message) {
    super(message);
  }
}
