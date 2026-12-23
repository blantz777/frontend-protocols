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
package net.blantz.protocol.backend;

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
