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

/**
 * The consuming application's text-completion engine (code autocomplete), optional: without a bean
 * of this type {@code POST /v1/completions} answers 404 and Ollama {@code /api/generate} sends
 * every request to the {@link ChatBackend}.
 */
@FunctionalInterface
public interface CompletionBackend {

  /**
   * Generates the completion, blocking until it is done. Sends {@link ChatEvent.Text} pieces as
   * they arrive and may end with {@link ChatEvent.Done} (returning ends it too); a failure is
   * thrown. The sink throws {@link ClientDisconnectedException} when the client is gone — let it
   * propagate so generation stops.
   *
   * @param request the request
   * @param sink receives the completion
   */
  void complete(CompletionRequest request, ChatSink sink);
}
