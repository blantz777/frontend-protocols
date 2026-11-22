package com.lantz.protocol.gemini;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.lantz.protocol.gemini.GeminiRequest.GeminiContent;
import com.lantz.protocol.gemini.GeminiRequest.GeminiContent.Part;
import java.util.Arrays;
import java.util.List;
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
}
