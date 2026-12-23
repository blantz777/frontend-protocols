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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import net.blantz.protocol.gemini.GeminiRequest.GeminiContent;
import net.blantz.protocol.gemini.GeminiRequest.GeminiContent.Part;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("GeminiService.firstUserText")
class GeminiFirstUserTextTest {

  @Test
  @DisplayName("the first non-model turn with text, its parts joined")
  void firstUserText() {
    assertNull(GeminiService.firstUserText(null));
    assertNull(GeminiService.firstUserText(new GeminiRequest(null, null, null)));
    final GeminiRequest body =
        new GeminiRequest(
            Arrays.asList(
                null,
                new GeminiContent("model", List.of(new Part("answer"))),
                new GeminiContent("user", null),
                new GeminiContent("user", Arrays.asList(null, new Part(null))),
                new GeminiContent("user", List.of(new Part("Rate "), new Part("this")))),
            null,
            null);
    assertEquals("Rate this", GeminiService.firstUserText(body));
  }

  @Test
  @DisplayName("no user text anywhere: null")
  void noUserText() {
    assertNull(
        GeminiService.firstUserText(
            new GeminiRequest(
                List.of(new GeminiContent("model", List.of(new Part("answer")))), null, null)));
  }

  @Test
  @DisplayName("the SSE reply is flushed to the client")
  void sseFlushed() throws Exception {
    final jakarta.servlet.http.HttpServletResponse res =
        org.mockito.Mockito.mock(jakarta.servlet.http.HttpServletResponse.class);
    final java.io.StringWriter text = new java.io.StringWriter();
    final java.io.PrintWriter writer = org.mockito.Mockito.spy(new java.io.PrintWriter(text));
    org.mockito.Mockito.when(res.getWriter()).thenReturn(writer);
    new GeminiService(
            new net.blantz.protocol.testutil.RecordingBackend("hi"),
            new GeminiAdapter(),
            new net.blantz.protocol.utils.SessionIdExtractor(),
            new com.fasterxml.jackson.databind.ObjectMapper())
        .generateSse(
            "m",
            new GeminiRequest(
                List.of(new GeminiContent("user", List.of(new Part("q")))), null, null),
            new org.springframework.mock.web.MockHttpServletRequest(),
            res);
    org.mockito.Mockito.verify(writer).flush();
    org.mockito.Mockito.verify(res).flushBuffer();
    assertTrue(text.toString().startsWith("data: "), text.toString());
  }
}
