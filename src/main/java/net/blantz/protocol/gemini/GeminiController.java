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

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.web.bind.annotation.*;

/**
 * Google Gemini API endpoints — delegates all logic to {@link GeminiService}.
 *
 * <p>Enabled when {@code wire.enable.gemini.controller=true} (default: disabled).
 *
 * <p>Endpoints:
 *
 * <ul>
 *   <li>{@code POST /v1beta/models/{model}:generateContent} — synchronous generation
 *   <li>{@code POST /v1beta/models/{model}:streamGenerateContent} — streaming generation (returns a
 *       single JSON response; true SSE streaming is not implemented)
 * </ul>
 */
@RestController
@ConditionalOnBooleanProperty(name = "wire.enable.gemini.controller")
public class GeminiController {

  private final GeminiService geminiService;

  /**
   * Creates a {@code GeminiController} backed by the given service.
   *
   * @param geminiService the service that handles all Gemini protocol logic
   */
  public GeminiController(final GeminiService geminiService) {
    this.geminiService = geminiService;
  }

  /**
   * Handles {@code POST /v1beta/models/{model}:generateContent}.
   *
   * @param model the Gemini model name from the path (used as the routing hint)
   * @param body the parsed Gemini request body
   * @param httpReq the incoming HTTP request (used for session ID extraction)
   * @return the agent's reply wrapped in a {@link GeminiResponse}
   */
  @PostMapping("/v1beta/models/{model}:generateContent")
  public GeminiResponse generate(
      @PathVariable("model") final String model,
      @RequestBody final GeminiRequest body,
      final HttpServletRequest httpReq) {
    return geminiService.generate(model, body, httpReq);
  }

  /**
   * Handles {@code POST /v1beta/models/{model}:streamGenerateContent}.
   *
   * <p>Writes the response synchronously as a single SSE event directly to the {@link
   * HttpServletResponse} output stream. Using the raw response avoids any async-emitter buffering
   * or header-commit ordering issues that can cause the Gemini CLI SDK to treat a valid response as
   * a failure and retry.
   *
   * @param model the Gemini model name from the path
   * @param body the parsed Gemini request body
   * @param httpReq the incoming HTTP request
   * @param httpResp the response used for direct SSE output
   * @throws Exception if writing to the response stream fails
   */
  @PostMapping(
      value = "/v1beta/models/{model}:streamGenerateContent",
      produces = "text/event-stream")
  public void stream(
      @PathVariable("model") final String model,
      @RequestBody final GeminiRequest body,
      final HttpServletRequest httpReq,
      final HttpServletResponse httpResp)
      throws Exception {
    geminiService.generateSse(model, body, httpReq, httpResp);
  }
}
