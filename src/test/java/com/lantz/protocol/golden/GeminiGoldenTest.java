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
package com.lantz.protocol.golden;

import static com.lantz.protocol.golden.Transcript.assertGolden;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.lantz.protocol.backend.ChatRequest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Golden wire transcripts for the Gemini endpoints (Gemini CLI). */
class GeminiGoldenTest {

  private final GoldenFixture f = new GoldenFixture();

  private static final String BODY =
      """
      {"systemInstruction":{"parts":[{"text":"You are a scorer"}]},
       "contents":[{"role":"user","parts":[{"text":"Rate this"}]}]}""";

  private static MockHttpServletRequestBuilder call(final String method) {
    return post("/v1beta/models/gemini-2.5-pro:" + method)
        .contentType(MediaType.APPLICATION_JSON)
        .content(BODY);
  }

  @Test
  void generate() {
    f.answer("5");
    assertGolden("gemini/generate", f.mvc(), call("generateContent"));
    assertEquals(List.of("You are a scorer\nRate this"), f.answeredPrompts);
    assertTrue(f.requests.get(0).has(ChatRequest.Flag.AUXILIARY), "scorer calls are auxiliary");
    // Keyed by the conversation's first user message, not the IP alone (Ai-router#18).
    assertEquals(1, f.sessions.size());
    assertTrue(f.sessions.get(0).matches("gemini:[0-9a-f]{16}"), f.sessions.get(0));
  }

  @Test
  void stream() {
    f.answer("Gemini answer.");
    assertGolden("gemini/stream", f.mvc(), call("streamGenerateContent"));
    assertEquals(List.of("Rate this"), f.answeredPrompts);
    assertFalse(f.requests.get(0).has(ChatRequest.Flag.AUXILIARY));
  }

  @Test
  void generateError() {
    f.fails(new IllegalStateException("backend down"));
    assertGolden("gemini/generate-error", f.mvc(), call("generateContent"));
  }

  @Test
  void streamError() {
    f.fails(new IllegalStateException("backend down"));
    assertGolden("gemini/stream-error", f.mvc(), call("streamGenerateContent"));
  }
}
