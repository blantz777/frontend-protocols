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
package net.blantz.protocol.stream;

import net.blantz.protocol.backend.ChatSink;

/**
 * One blocking backend call that sends its answer to a sink — a chat ({@code backend.chat(request,
 * sink)}) or a completion ({@code completions.complete(request, sink)}).
 */
@FunctionalInterface
public interface BackendCall {

  /**
   * Runs the call.
   *
   * @param sink receives the answer
   */
  void call(ChatSink sink);
}
