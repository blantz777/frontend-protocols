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
