package com.lantz.protocol.backend;

import org.jspecify.annotations.Nullable;

/**
 * Thrown by a {@link ChatSink} when the client has gone away (closed the connection, or the stream
 * timed out). A backend lets it propagate, which stops the generation: nobody is reading.
 */
public class ClientDisconnectedException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param cause the write failure that revealed the disconnect
   */
  public ClientDisconnectedException(final @Nullable Throwable cause) {
    super("Client disconnected", cause);
  }
}
