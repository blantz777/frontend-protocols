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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("GeminiController")
class GeminiControllerTest {

  @Mock private GeminiService service;
  @Mock private HttpServletRequest request;
  @Mock private HttpServletResponse response;
  private GeminiController controller;

  @BeforeEach
  void setUp() {
    controller = new GeminiController(service);
  }

  private GeminiRequest buildRequest() {
    return new GeminiRequest(
        List.of(
            new GeminiRequest.GeminiContent(
                "user", List.of(new GeminiRequest.GeminiContent.Part("hello")))),
        null,
        null);
  }

  @Test
  @DisplayName("POST generateContent delegates to GeminiService")
  void generateDelegate() {
    GeminiRequest body = buildRequest();
    GeminiResponse expected = GeminiResponse.of("hi");
    when(service.generate("gemini-pro", body, request)).thenReturn(expected);

    GeminiResponse result = controller.generate("gemini-pro", body, request);

    assertAll(
        () -> assertSame(expected, result),
        () -> verify(service).generate("gemini-pro", body, request));
  }

  @Test
  @DisplayName("POST streamGenerateContent delegates to generateSse with HttpServletResponse")
  void streamDelegate() throws Exception {
    GeminiRequest body = buildRequest();

    controller.stream("gemini-pro", body, request, response);

    verify(service).generateSse("gemini-pro", body, request, response);
  }
}
