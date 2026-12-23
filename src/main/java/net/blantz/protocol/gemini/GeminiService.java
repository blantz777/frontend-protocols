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

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import net.blantz.protocol.backend.ChatBackend;
import net.blantz.protocol.backend.ChatRequest;
import net.blantz.protocol.backend.Protocol;
import net.blantz.protocol.stream.Streams;
import net.blantz.protocol.utils.SessionIdExtractor;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Business logic for the Google Gemini API wire format. */
@Service
public class GeminiService {

  private static final Logger log = LoggerFactory.getLogger(GeminiService.class);

  private final ChatBackend backend;
  private final GeminiAdapter adapter;
  private final SessionIdExtractor sessionIds;
  private final ObjectMapper objectMapper;

  /**
   * Creates a {@code GeminiService} with all required collaborators injected by Spring.
   *
   * @param backend answers the chats
   * @param adapter Gemini wire-format translation utility
   * @param sessionIds per-client session ID strategy
   * @param objectMapper shared Jackson mapper
   */
  public GeminiService(
      final ChatBackend backend,
      final GeminiAdapter adapter,
      final SessionIdExtractor sessionIds,
      final ObjectMapper objectMapper) {
    this.backend = backend;
    this.adapter = adapter;
    this.sessionIds = sessionIds;
    this.objectMapper = objectMapper;
  }

  /**
   * Synchronous generation — used by the Gemini CLI's internal complexity scorer. The request is
   * flagged {@link ChatRequest.Flag#AUXILIARY} so the backend keeps scorer exchanges out of the
   * user's conversation memory, and includes the system instruction (the scoring rubric).
   *
   * @param model Gemini model name from the path
   * @param body the parsed Gemini request body
   * @param httpReq the incoming HTTP request (used for session ID extraction)
   * @return the agent's reply wrapped in a {@link GeminiResponse}
   */
  public GeminiResponse generate(
      final String model, final GeminiRequest body, final HttpServletRequest httpReq) {
    final String sessionId = sessionIds.extractGemini(httpReq, firstUserText(body));
    final String prompt = adapter.toPrompt(body);
    log.info(
        "GeminiService: model={} sessionId={} prompt={} chars", model, sessionId, prompt.length());
    final ChatRequest request =
        ChatRequest.builder(Protocol.GEMINI, prompt)
            .model(model)
            .sessionId(sessionId)
            .flag(ChatRequest.Flag.AUXILIARY)
            .build();
    return adapter.toResponse(Streams.collect(backend, request).text());
  }

  /**
   * Streaming variant: the backend answers in one piece (the system instruction — the CLI's 30 KB
   * agent prompt — is left out), written as a single SSE event directly to {@link
   * HttpServletResponse}. Async emitters caused buffering/header-ordering issues that made the
   * Gemini CLI SDK reject valid responses. A failure, which happens before anything is written,
   * reaches {@link GeminiErrorAdvice}.
   *
   * @param model the Gemini model name from the path
   * @param body the parsed Gemini request body
   * @param httpReq the incoming HTTP request (used for session ID extraction)
   * @param httpResp the response used for direct SSE output
   * @throws Exception if writing to the response stream fails
   */
  public void generateSse(
      final String model,
      final GeminiRequest body,
      final HttpServletRequest httpReq,
      final HttpServletResponse httpResp)
      throws Exception {
    final String sessionId = sessionIds.extractGemini(httpReq, firstUserText(body));
    final String prompt = adapter.toPrompt(body, false);
    log.info(
        "GeminiService SSE: model={} sessionId={} prompt={} chars",
        model,
        sessionId,
        prompt.length());

    final ChatRequest request =
        ChatRequest.builder(Protocol.GEMINI, prompt).model(model).sessionId(sessionId).build();
    final String reply = Streams.collect(backend, request).text();

    log.debug("GeminiService SSE dispatch complete: {} chars", reply.length());

    final GeminiResponse response = adapter.toResponse(reply);
    final String json = objectMapper.writeValueAsString(response);

    httpResp.setContentType("text/event-stream");
    httpResp.setCharacterEncoding(StandardCharsets.UTF_8);
    httpResp.setHeader("Cache-Control", "no-cache");
    httpResp.setHeader("X-Accel-Buffering", "no");

    final var writer = httpResp.getWriter();
    writer.write("data: " + json + "\n\n");
    writer.flush();
    httpResp.flushBuffer();
  }

  /** The text of the conversation's first user turn, or {@code null}. */
  static @Nullable String firstUserText(final GeminiRequest body) {
    if (body == null || body.contents() == null) return null;
    for (final GeminiRequest.GeminiContent c : body.contents()) {
      if (c != null && !"model".equals(c.role()) && c.parts() != null) {
        final StringBuilder sb = new StringBuilder();
        c.parts()
            .forEach(
                p -> {
                  if (p != null && p.text() != null) sb.append(p.text());
                });
        if (!sb.isEmpty()) return sb.toString();
      }
    }
    return null;
  }
}
