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
package net.blantz.protocol.utils;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Derives a stable session ID from the incoming HTTP request using a per-client strategy.
 *
 * <p>A client that resends its whole conversation and names no session (OpenAI, Ollama and Gemini
 * clients) is keyed by its IP plus the conversation's first user message ({@link
 * #fromConversation}), so two windows on one machine have their own sessions (Ai-router#18); the
 * bare IP is only the last resort.
 *
 * <ul>
 *   <li><strong>OpenWebUI</strong> — reads the {@code id} field from the OpenAI request body (set
 *       as the conversation ID before calling this method).
 *   <li><strong>Claude Code / Anthropic format</strong> ({@code /v1/messages}) — computes {@code
 *       SHA-256(apiKey + ":" + hourBucket)} and uses the first 16 hex characters. Falls back to the
 *       client's remote IP when the key is the conventional placeholder {@code "local"}.
 *   <li><strong>React / React Native apps</strong> — reads the {@code X-Session-Id} request header.
 *   <li><strong>Continue.dev and other OpenAI clients without a session</strong> — {@link #extract}
 *       returns {@code null}; {@code OpenAiService} then derives one from the conversation with
 *       {@link #fromConversation}.
 * </ul>
 */
@Component
public class SessionIdExtractor {

  /** Creates a {@code SessionIdExtractor}. */
  public SessionIdExtractor() {}

  /**
   * Derives a stable session ID for the given request.
   *
   * @param req the incoming HTTP request
   * @param conversationId the {@code id} field from the OpenAI request body (OpenWebUI), or {@code
   *     null} if not present
   * @param apiKey the raw {@code Authorization} header value, or {@code null}
   * @return a stable session identifier string, or {@code null} for Continue.dev clients
   */
  public @Nullable String extract(
      HttpServletRequest req, @Nullable String conversationId, @Nullable String apiKey) {
    // React / RN apps send an explicit session header
    String xSessionId = req.getHeader("X-Session-Id");
    if (xSessionId != null && !xSessionId.isBlank()) {
      return "react:" + xSessionId;
    }

    // OpenWebUI sends the conversation id in the request body
    if (conversationId != null && !conversationId.isBlank()) {
      return "openwebui:" + conversationId;
    }

    // Anthropic format (Claude Code) — tie memory to the API key for one-hour buckets.
    // When the key is the conventional placeholder "local", fall back to the client's
    // remote IP so each machine still gets a distinct, stable session identity.
    String requestUri = req.getRequestURI();
    if (requestUri != null && requestUri.startsWith("/v1/messages")) {
      String keyPart =
          (apiKey != null && !apiKey.isBlank() && !"local".equalsIgnoreCase(apiKey))
              ? apiKey
              : req.getRemoteAddr(); // "local" key → identify by client IP instead
      String hourBucket = String.valueOf(Instant.now().getEpochSecond() / 3600);
      return "claude:" + sha256(keyPart + ":" + hourBucket).substring(0, 16);
    }

    // Ollama /api/chat with no conversation id — stable session per client IP
    if (requestUri != null && requestUri.startsWith("/api/chat")) {
      return "ollama:" + req.getRemoteAddr();
    }

    // Continue.dev sends the full message history in each request body — no server-side memory
    // needed
    return null;
  }

  /**
   * Claude Code's own session, when the request carries one: the {@code X-Claude-Code-Session-Id}
   * header, else the {@code session_<uuid>} part of the body's {@code metadata.user_id} (older
   * releases), else a {@code session_id} field when {@code user_id} is itself JSON (newer ones).
   *
   * <p>Each Claude Code window has its own session, so two windows on one machine no longer share
   * memory — or, through the specialist dedup, receive each other's answers — as they did with the
   * API-key/IP-plus-hour id {@link #extract} falls back to.
   *
   * @param req the incoming HTTP request
   * @param body the Anthropic request body
   * @return {@code "claude:"} plus 16 hex characters, or {@code null} when there is no session
   */
  public @Nullable String claudeCodeSession(HttpServletRequest req, @Nullable JsonNode body) {
    String session = req.getHeader("X-Claude-Code-Session-Id");
    if (session == null || session.isBlank()) {
      String userId = body == null ? "" : body.path("metadata").path("user_id").asText("");
      Matcher m = CLAUDE_SESSION.matcher(userId);
      session = m.find() ? m.group(1) : jsonSessionId(userId);
    }
    return session == null || session.isBlank()
        ? null
        : "claude:" + sha256(session).substring(0, 16);
  }

  private static final Pattern CLAUDE_SESSION = Pattern.compile("session_([0-9a-fA-F-]{8,})");
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static @Nullable String jsonSessionId(String userId) {
    if (!userId.startsWith("{")) return null;
    try {
      return MAPPER.readTree(userId).path("session_id").asText(null);
    } catch (JsonProcessingException e) {
      return null;
    }
  }

  /**
   * Derives a session ID for an OpenAI-format client that sent none (no {@code X-Session-Id}, no
   * body {@code id}) from its conversation: the client's IP plus the conversation's first user
   * message. Such clients (the router's own {@code /chat} page, Continue.dev) resend the whole
   * conversation every turn, so the first user message stays the same for the life of a
   * conversation. Without this, every turn got a new random session and the agents' chat memory
   * (RAG, brainiac, …) started empty each time.
   *
   * <p>Two conversations from one machine that open with the same message share a session until it
   * goes idle; that costs a little stray history, not a wrong route.
   *
   * @param req the incoming HTTP request
   * @param firstUserMessage the text of the conversation's first user message
   * @return {@code "openai:"} plus 16 hex characters, or {@code null} if there's no message
   */
  public @Nullable String fromConversation(
      HttpServletRequest req, @Nullable String firstUserMessage) {
    return fromConversation(req, "openai", firstUserMessage);
  }

  /**
   * {@link #fromConversation(HttpServletRequest, String)} for another protocol's clients (Ollama,
   * Gemini), which also resend the whole conversation: Ai-router#18, where every window on a
   * machine shared one session (and a "yes" in one confirmed a tool call held in another).
   *
   * @param req the incoming HTTP request
   * @param protocol the id's prefix ({@code ollama}, {@code gemini})
   * @param firstUserMessage the text of the conversation's first user message
   * @return {@code protocol + ":"} plus 16 hex characters, or {@code null} if there's no message
   */
  public @Nullable String fromConversation(
      HttpServletRequest req, String protocol, @Nullable String firstUserMessage) {
    if (firstUserMessage == null || firstUserMessage.isBlank()) return null;
    return protocol + ":" + sha256(req.getRemoteAddr() + "\n" + firstUserMessage).substring(0, 16);
  }

  /**
   * Derives a session ID for Gemini-format requests.
   *
   * <p>Prefers the {@code X-Session-Id} header when present. Falls back to the client's remote IP
   * address prefixed with {@code "gemini:"} since Gemini clients do not send a persistent session
   * token.
   *
   * @param req the incoming HTTP request
   * @return a session identifier string, never {@code null}
   */
  public String extractGemini(HttpServletRequest req) {
    return extractGemini(req, null);
  }

  /**
   * {@link #extractGemini(HttpServletRequest)}, keyed by the conversation when there is no header:
   * the client's IP plus the conversation's first user message (Ai-router#18).
   *
   * @param req the incoming HTTP request
   * @param firstUserMessage the conversation's first user message, or {@code null}
   * @return a session identifier string, never {@code null}
   */
  public String extractGemini(HttpServletRequest req, @Nullable String firstUserMessage) {
    String xSession = req.getHeader("X-Session-Id");
    if (xSession != null && !xSession.isBlank()) return xSession;
    String derived = fromConversation(req, "gemini", firstUserMessage);
    return derived != null ? derived : "gemini:" + req.getRemoteAddr();
  }

  private String sha256(String input) {
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      byte[] hash = md.digest(input.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 not available", e);
    }
  }
}
