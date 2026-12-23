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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("SessionIdExtractor")
class SessionIdExtractorTest {

  private SessionIdExtractor extractor;

  @Mock private HttpServletRequest request;

  @BeforeEach
  void setUp() {
    extractor = new SessionIdExtractor();
  }

  // ── extract ───────────────────────────────────────────────────────────────

  @Nested
  @DisplayName("extract")
  class Extract {

    @Test
    @DisplayName("returns react: prefix when X-Session-Id header is present")
    void reactSessionHeader() {
      when(request.getHeader("X-Session-Id")).thenReturn("my-session-123");
      String result = extractor.extract(request, null, null);
      assertEquals("react:my-session-123", result);
    }

    @Test
    @DisplayName("returns openwebui: prefix when conversationId is present and no X-Session-Id")
    void openWebUiConversationId() {
      when(request.getHeader("X-Session-Id")).thenReturn(null);
      String result = extractor.extract(request, "conv-abc", null);
      assertEquals("openwebui:conv-abc", result);
    }

    @Test
    @DisplayName("returns claude: prefix for /v1/messages with a real API key")
    void anthropicWithRealKey() {
      when(request.getHeader("X-Session-Id")).thenReturn(null);
      when(request.getRequestURI()).thenReturn("/v1/messages");
      String result = extractor.extract(request, null, "sk-ant-realkey123");
      assertAll(
          () -> assertNotNull(result),
          () -> assertTrue(result.startsWith("claude:")),
          () -> assertEquals(7 + 16, result.length())); // "claude:" + 16 hex chars
    }

    @Test
    @DisplayName("returns claude: prefix using remote IP when key is 'local'")
    void anthropicWithLocalKey() {
      when(request.getHeader("X-Session-Id")).thenReturn(null);
      when(request.getRequestURI()).thenReturn("/v1/messages");
      when(request.getRemoteAddr()).thenReturn("192.168.1.100");
      String result = extractor.extract(request, null, "local");
      assertNotNull(result);
      assertTrue(result.startsWith("claude:"));
    }

    @Test
    @DisplayName("returns claude: prefix using remote IP when apiKey is null")
    void anthropicWithNullKey() {
      when(request.getHeader("X-Session-Id")).thenReturn(null);
      when(request.getRequestURI()).thenReturn("/v1/messages");
      when(request.getRemoteAddr()).thenReturn("10.0.0.1");
      String result = extractor.extract(request, null, null);
      assertNotNull(result);
      assertTrue(result.startsWith("claude:"));
    }

    @Test
    @DisplayName("returns claude: prefix using remote IP when apiKey is blank")
    void anthropicWithBlankKey() {
      when(request.getHeader("X-Session-Id")).thenReturn(null);
      when(request.getRequestURI()).thenReturn("/v1/messages");
      when(request.getRemoteAddr()).thenReturn("10.0.0.1");
      String result = extractor.extract(request, null, "  ");
      assertNotNull(result);
      assertTrue(result.startsWith("claude:"));
    }

    @Test
    @DisplayName("returns null for Continue.dev (no header, no conversationId, not /v1/messages)")
    void continueDev() {
      when(request.getHeader("X-Session-Id")).thenReturn(null);
      when(request.getRequestURI()).thenReturn("/v1/chat/completions");
      String result = extractor.extract(request, null, null);
      assertNull(result);
    }

    @Test
    @DisplayName("X-Session-Id blank falls through to conversationId check")
    void blankXSessionIdFallsThrough() {
      when(request.getHeader("X-Session-Id")).thenReturn("  ");
      String result = extractor.extract(request, "conv-xyz", null);
      assertEquals("openwebui:conv-xyz", result);
    }

    @Test
    @DisplayName("blank conversationId falls through to URI check")
    void blankConversationIdFallsThrough() {
      when(request.getHeader("X-Session-Id")).thenReturn(null);
      when(request.getRequestURI()).thenReturn("/v1/messages");
      when(request.getRemoteAddr()).thenReturn("127.0.0.1");
      String result = extractor.extract(request, "  ", "local");
      assertTrue(result.startsWith("claude:"));
    }

    @Test
    @DisplayName("null requestURI falls through to null return (Continue.dev path)")
    void nullRequestUri() {
      when(request.getHeader("X-Session-Id")).thenReturn(null);
      when(request.getRequestURI()).thenReturn(null);
      String result = extractor.extract(request, null, null);
      assertNull(result); // null URI → condition false → Continue.dev null return
    }

    @Test
    @DisplayName("two calls with same key and hour bucket return the same session id")
    void sameKeyProducesSameId() {
      when(request.getHeader("X-Session-Id")).thenReturn(null);
      when(request.getRequestURI()).thenReturn("/v1/messages");
      String r1 = extractor.extract(request, null, "sk-ant-mykey");
      String r2 = extractor.extract(request, null, "sk-ant-mykey");
      assertEquals(r1, r2);
    }
  }

  // ── extractGemini ─────────────────────────────────────────────────────────

  @Nested
  @DisplayName("extractGemini")
  class ExtractGemini {

    @Test
    @DisplayName("returns X-Session-Id header value when present")
    void withSessionHeader() {
      when(request.getHeader("X-Session-Id")).thenReturn("gemini-session-abc");
      assertEquals("gemini-session-abc", extractor.extractGemini(request));
    }

    @Test
    @DisplayName("keys by the conversation when there is a first message, else the IP")
    void geminiByConversation() {
      final org.springframework.mock.web.MockHttpServletRequest r =
          new org.springframework.mock.web.MockHttpServletRequest();
      r.setRemoteAddr("10.0.0.5");
      final String a = extractor.extractGemini(r, "hi");
      assertTrue(a.matches("gemini:[0-9a-f]{16}"));
      assertNotEquals(a, extractor.extractGemini(r, "other"));
      assertEquals("gemini:10.0.0.5", extractor.extractGemini(r, " "));
      assertNull(extractor.fromConversation(r, "ollama", null));
    }

    @Test
    @DisplayName("returns gemini: + remoteAddr when X-Session-Id is absent")
    void withoutSessionHeader() {
      when(request.getHeader("X-Session-Id")).thenReturn(null);
      when(request.getRemoteAddr()).thenReturn("10.0.0.5");
      assertEquals("gemini:10.0.0.5", extractor.extractGemini(request));
    }

    @Test
    @DisplayName("returns gemini: + remoteAddr when X-Session-Id is blank")
    void withBlankSessionHeader() {
      when(request.getHeader("X-Session-Id")).thenReturn("  ");
      when(request.getRemoteAddr()).thenReturn("10.0.0.6");
      assertEquals("gemini:10.0.0.6", extractor.extractGemini(request));
    }
  }

  @Nested
  @DisplayName("fromConversation")
  class FromConversation {

    @Test
    @DisplayName("same IP and first message → same session; different IP → different")
    void stableAndPerClient() {
      when(request.getRemoteAddr()).thenReturn("10.0.0.247", "10.0.0.247", "10.0.0.9");
      String a = extractor.fromConversation(request, "What is the Kessel Run?");
      String b = extractor.fromConversation(request, "What is the Kessel Run?");
      String c = extractor.fromConversation(request, "What is the Kessel Run?");
      assertAll(
          () -> assertTrue(a.startsWith("openai:")),
          () -> assertEquals(23, a.length()),
          () -> assertEquals(a, b),
          () -> assertNotEquals(a, c));
    }

    @Test
    @DisplayName("a different first message → a different session")
    void perConversation() {
      when(request.getRemoteAddr()).thenReturn("10.0.0.247");
      assertNotEquals(
          extractor.fromConversation(request, "What is JPA?"),
          extractor.fromConversation(request, "What is the Kessel Run?"));
    }

    @Test
    @DisplayName("no first message → null")
    void noMessage() {
      assertAll(
          () -> assertNull(extractor.fromConversation(request, null)),
          () -> assertNull(extractor.fromConversation(request, " ")));
    }
  }

  @Nested
  @DisplayName("claudeCodeSession")
  class ClaudeCodeSession {

    private final com.fasterxml.jackson.databind.ObjectMapper mapper =
        new com.fasterxml.jackson.databind.ObjectMapper();

    private String expected(String session) throws Exception {
      byte[] hash =
          java.security.MessageDigest.getInstance("SHA-256")
              .digest(session.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      return "claude:" + java.util.HexFormat.of().formatHex(hash).substring(0, 16);
    }

    private com.fasterxml.jackson.databind.JsonNode bodyWithUserId(String userId) {
      com.fasterxml.jackson.databind.node.ObjectNode body = mapper.createObjectNode();
      body.putObject("metadata").put("user_id", userId);
      return body;
    }

    @Test
    @DisplayName("X-Claude-Code-Session-Id header wins over the body")
    void headerWins() throws Exception {
      when(request.getHeader("X-Claude-Code-Session-Id")).thenReturn("abc-session");
      String id =
          extractor.claudeCodeSession(
              request, bodyWithUserId("user_x_session_11111111-2222-3333-4444-555555555555"));
      assertAll(
          () -> assertEquals(expected("abc-session"), id), () -> assertEquals(23, id.length()));
    }

    @Test
    @DisplayName("blank header falls back to session_<uuid> in metadata.user_id")
    void blankHeaderUsesUserIdSession() throws Exception {
      when(request.getHeader("X-Claude-Code-Session-Id")).thenReturn(" ");
      String uuid = "0a1b2c3d-4e5f-6789-abcd-ef0123456789";
      String id =
          extractor.claudeCodeSession(
              request, bodyWithUserId("user_deadbeef_account_xyz_session_" + uuid));
      assertEquals(expected(uuid), id);
    }

    @Test
    @DisplayName("JSON user_id with a session_id field (newer Claude Code)")
    void jsonUserIdSessionId() throws Exception {
      String userId = "{\"device_id\":\"d1\",\"session_id\":\"s-42\"}";
      String id = extractor.claudeCodeSession(request, bodyWithUserId(userId));
      assertEquals(expected("s-42"), id);
    }

    @Test
    @DisplayName("different sessions give different ids; the same session the same id")
    void distinctPerSession() {
      String a = extractor.claudeCodeSession(request, bodyWithUserId("{\"session_id\":\"a\"}"));
      String a2 = extractor.claudeCodeSession(request, bodyWithUserId("{\"session_id\":\"a\"}"));
      String b = extractor.claudeCodeSession(request, bodyWithUserId("{\"session_id\":\"b\"}"));
      assertAll(() -> assertEquals(a, a2), () -> assertNotEquals(a, b));
    }

    @Test
    @DisplayName("invalid JSON user_id → null")
    void invalidJsonUserId() {
      assertNull(extractor.claudeCodeSession(request, bodyWithUserId("{not json")));
    }

    @Test
    @DisplayName("JSON user_id without session_id, or with a blank one → null")
    void jsonWithoutSessionId() {
      assertAll(
          () ->
              assertNull(
                  extractor.claudeCodeSession(request, bodyWithUserId("{\"device_id\":\"d\"}"))),
          () ->
              assertNull(
                  extractor.claudeCodeSession(request, bodyWithUserId("{\"session_id\":\"\"}"))));
    }

    @Test
    @DisplayName("plain user_id with no session part → null")
    void plainUserIdNoSession() {
      assertAll(
          () -> assertNull(extractor.claudeCodeSession(request, bodyWithUserId("user_abc"))),
          // too short to be a session id (fewer than 8 hex/dash chars)
          () -> assertNull(extractor.claudeCodeSession(request, bodyWithUserId("session_abc"))));
    }

    @Test
    @DisplayName("no header, no metadata, or a null body → null")
    void nothingToGoOn() {
      assertAll(
          () -> assertNull(extractor.claudeCodeSession(request, mapper.createObjectNode())),
          () -> assertNull(extractor.claudeCodeSession(request, null)));
    }
  }

  // ── edge cases (mutation testing) ─────────────────────────────────────────

  @Nested
  @DisplayName("edge cases")
  class EdgeCases {

    private org.springframework.mock.web.MockHttpServletRequest messages() {
      return new org.springframework.mock.web.MockHttpServletRequest("POST", "/v1/messages");
    }

    @Test
    @DisplayName("Claude Code: each API key has its own session, hashed with the hour")
    void apiKeysDiffer() throws Exception {
      final String a = extractor.extract(messages(), null, "sk-a");
      final String b = extractor.extract(messages(), null, "sk-b");
      final java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
      final String expected =
          "claude:"
              + java.util.HexFormat.of()
                  .formatHex(
                      md.digest(
                          ("sk-a:" + java.time.Instant.now().getEpochSecond() / 3600)
                              .getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                  .substring(0, 16);
      assertAll(() -> assertNotEquals(a, b), () -> assertEquals(expected, a));
    }

    @Test
    @DisplayName("a metadata user_id that is not a JSON object carries no session")
    void userIdNotAnObject() throws Exception {
      final com.fasterxml.jackson.databind.node.ObjectNode body =
          new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
      body.putObject("metadata").put("user_id", " {\"session_id\":\"abc\"}");
      assertNull(extractor.claudeCodeSession(messages(), body));
    }
  }
}
