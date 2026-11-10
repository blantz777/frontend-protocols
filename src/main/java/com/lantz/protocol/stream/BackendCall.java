package com.lantz.protocol.stream;

import com.lantz.protocol.backend.ChatSink;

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
