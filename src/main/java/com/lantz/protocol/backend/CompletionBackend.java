package com.lantz.protocol.backend;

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
