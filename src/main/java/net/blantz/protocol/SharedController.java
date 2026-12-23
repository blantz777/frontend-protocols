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
package net.blantz.protocol;

import jakarta.servlet.http.HttpServletRequest;
import net.blantz.protocol.anthropic.AnthropicService;
import net.blantz.protocol.openai.OpenAiService;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Shared protocol endpoints that span multiple wire formats.
 *
 * <p>Currently owns {@code GET /v1/models}, which must be reachable regardless of which individual
 * protocol controllers are enabled. When both Anthropic and OpenAI controllers are enabled the
 * response format is chosen by inspecting the request headers; when only one is enabled its format
 * is used unconditionally.
 *
 * <p>Enabled whenever at least one of the Anthropic or OpenAI controllers is active. Both service
 * dependencies are optional ({@code @Nullable}) so the controller boots cleanly in any
 * single-protocol configuration.
 *
 * <p>Registered whenever a wire protocol is enabled. Do NOT add
 * {@code @ConditionalOnMissingBean(SharedController.class)} here: this is a component-scanned
 * class, and {@code @ConditionalOnMissingBean} is only reliable on auto-configuration classes — on
 * a scanned bean it evaluates against itself and permanently suppresses registration (which broke
 * {@code GET /v1/models}). A consuming application that wants to override it should exclude this
 * class from its component scan and supply its own controller instead.
 */
@RestController
@ConditionalOnExpression(
    "${wire.enable.anthropic.controller:false} || ${wire.enable.openai.controller:false}")
public class SharedController {

  /** Present when {@code wire.enable.anthropic.controller=true}. */
  private final @Nullable AnthropicService anthropicService;

  /** Present when {@code wire.enable.openai.controller=true}. */
  private final @Nullable OpenAiService openAiService;

  /**
   * Creates a {@code SharedController}.
   *
   * @param anthropicService the Anthropic service, or {@code null} when that protocol is disabled
   * @param openAiService the OpenAI service, or {@code null} when that protocol is disabled
   */
  public SharedController(
      @Nullable final AnthropicService anthropicService,
      @Nullable final OpenAiService openAiService) {
    this.anthropicService = anthropicService;
    this.openAiService = openAiService;
  }

  /**
   * Returns the cluster model catalogue.
   *
   * <p>Response format is chosen by header:
   *
   * <ul>
   *   <li>{@code anthropic-version} or {@code x-api-key} header present → Anthropic wire format
   *       with {@code claude-} prefixed model IDs (required by Claude Code's model picker, which
   *       silently drops IDs that don't start with {@code claude}/{@code anthropic}).
   *   <li>All other requests → OpenAI wire format.
   * </ul>
   *
   * <p>Falls back to whichever service is available when the other is disabled.
   *
   * @param req the incoming HTTP request (inspected for {@code anthropic-version} / {@code
   *     x-api-key} headers)
   * @return a {@code 200 OK} response containing the model catalogue in the appropriate format
   */
  @GetMapping(value = "/v1/models", produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<?> listModels(final HttpServletRequest req) {
    // Claude Code and the Anthropic SDK authenticate with `Authorization: Bearer` (not
    // `x-api-key`) but always send the mandatory `anthropic-version` header — that, or an explicit
    // `x-api-key`, marks an Anthropic client that needs the `claude-`-prefixed Anthropic catalogue.
    final boolean isAnthropicClient =
        req.getHeader("anthropic-version") != null || req.getHeader("x-api-key") != null;

    if (isAnthropicClient && anthropicService != null) {
      return anthropicService.handleListModels();
    }
    if (openAiService != null) {
      return openAiService.handleListModels();
    }
    // Fallback: only the Anthropic controller is enabled.
    if (anthropicService != null) {
      return anthropicService.handleListModels();
    }
    return ResponseEntity.notFound().build();
  }
}
