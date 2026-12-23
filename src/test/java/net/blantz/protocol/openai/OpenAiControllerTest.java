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
package net.blantz.protocol.openai;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;

@ExtendWith(MockitoExtension.class)
@DisplayName("OpenAiController")
class OpenAiControllerTest {

  @Mock private OpenAiService service;
  @Mock private HttpServletRequest request;
  private OpenAiController controller;
  private final ObjectMapper mapper = new ObjectMapper();

  @BeforeEach
  void setUp() {
    controller = new OpenAiController(service);
  }

  @Test
  @DisplayName("POST /v1/chat/completions delegates to OpenAiService")
  void chatCompletionsDelegate() {
    ObjectNode body = mapper.createObjectNode();
    Object expected = ResponseEntity.ok(mapper.createObjectNode());
    when(service.handleChatCompletions(body, request)).thenReturn(expected);

    Object result = controller.chatCompletions(body, request);

    assertAll(
        () -> assertSame(expected, result),
        () -> verify(service).handleChatCompletions(body, request));
  }
}
