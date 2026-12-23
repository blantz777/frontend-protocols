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
package net.blantz.protocol.gemini;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * Serialization model for the Google Gemini {@code generateContent} / {@code streamGenerateContent}
 * response.
 *
 * <p>Includes {@code usageMetadata} and {@code index} on each candidate — fields the Gemini CLI SDK
 * checks to confirm the stream is complete. Without {@code usageMetadata} the client treats every
 * SSE event as partial and retries indefinitely.
 *
 * <p>Use the factory method {@link #of(String)} to build a response from a plain text string.
 *
 * @param candidates list of response candidates (always one in this router's output)
 * @param usageMetadata token-count summary required by the Gemini CLI SDK
 */
public record GeminiResponse(
    List<Candidate> candidates, @JsonProperty("usageMetadata") UsageMetadata usageMetadata) {

  /**
   * A single response candidate.
   *
   * @param content the generated content
   * @param finishReason the reason generation stopped (e.g. {@code "STOP"})
   * @param index zero-based candidate index
   */
  public record Candidate(Content content, String finishReason, int index) {
    /**
     * The content of a candidate response.
     *
     * @param role the model role (always {@code "model"})
     * @param parts the text parts of the response
     */
    public record Content(String role, List<Part> parts) {
      /**
       * A text fragment within a {@link Content}.
       *
       * @param text the text content
       */
      public record Part(String text) {}
    }
  }

  /**
   * Token usage summary for the Gemini CLI SDK.
   *
   * @param promptTokenCount approximate number of tokens in the prompt
   * @param candidatesTokenCount approximate number of tokens in the response
   * @param totalTokenCount sum of prompt and candidates token counts
   */
  public record UsageMetadata(
      @JsonProperty("promptTokenCount") int promptTokenCount,
      @JsonProperty("candidatesTokenCount") int candidatesTokenCount,
      @JsonProperty("totalTokenCount") int totalTokenCount) {}

  /**
   * Creates a {@link GeminiResponse} wrapping a single plain-text reply. Token counts are
   * approximated at 1 token per 4 characters.
   *
   * @param text the assistant's reply text
   * @return a {@code GeminiResponse} with one candidate, {@code finishReason="STOP"}, and populated
   *     {@code usageMetadata}
   */
  public static GeminiResponse of(final String text) {
    final int outputTokens = Math.max(1, text.length() / 4);
    return new GeminiResponse(
        List.of(
            new Candidate(
                new Candidate.Content("model", List.of(new Candidate.Content.Part(text))),
                "STOP",
                0)),
        new UsageMetadata(0, outputTokens, outputTokens));
  }
}
