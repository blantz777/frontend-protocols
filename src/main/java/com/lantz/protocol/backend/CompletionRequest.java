package com.lantz.protocol.backend;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A text-completion request: code autocomplete (fill-in-the-middle when {@code suffix} is given) or
 * a plain continuation of {@code prompt}. Decoded from OpenAI {@code POST /v1/completions} and
 * Ollama {@code POST /api/generate} with a {@code suffix} or {@code raw: true}.
 *
 * @param protocol the wire protocol it arrived on
 * @param model the model the client named ({@code ""} when none)
 * @param prompt the text before the cursor, or the whole prompt when {@code raw}
 * @param suffix the text after the cursor, or {@code null} for a plain continuation
 * @param maxTokens the most tokens to generate, or {@code null} for the backend's default
 * @param temperature the sampling temperature, or {@code null} for the backend's default
 * @param stop sequences that end the completion, never {@code null}
 * @param stream whether the client wants the completion streamed
 * @param raw the client already formatted the prompt for the model (its own FIM tokens): send it as
 *     is
 */
public record CompletionRequest(
    Protocol protocol,
    String model,
    String prompt,
    @Nullable String suffix,
    @Nullable Integer maxTokens,
    @Nullable Double temperature,
    List<String> stop,
    boolean stream,
    boolean raw) {

  /** Null-safe defaults: an empty model and prompt, no stop sequences. */
  public CompletionRequest {
    model = model == null ? "" : model; // NOPMD - compact constructor parameter
    prompt = prompt == null ? "" : prompt; // NOPMD - compact constructor parameter
    stop = stop == null ? List.of() : List.copyOf(stop); // NOPMD
  }
}
