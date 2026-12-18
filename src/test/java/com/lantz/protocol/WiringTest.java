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
package com.lantz.protocol;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lantz.protocol.anthropic.AnthropicErrorAdvice;
import com.lantz.protocol.anthropic.AnthropicService;
import com.lantz.protocol.backend.ChatBackend;
import com.lantz.protocol.backend.ChatRequest;
import com.lantz.protocol.backend.ChatSink;
import com.lantz.protocol.backend.ModelInfo;
import com.lantz.protocol.gemini.GeminiController;
import com.lantz.protocol.ollama.OllamaController;
import com.lantz.protocol.openai.OpenAiController;
import com.lantz.protocol.openai.OpenAiErrorAdvice;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;

/** The library's beans wire from component scanning plus one {@link ChatBackend} bean. */
class WiringTest {

  @Configuration
  @ComponentScan("com.lantz.protocol")
  static class App {
    @Bean
    ChatBackend backend() {
      return new ChatBackend() {
        @Override
        public void chat(final ChatRequest request, final ChatSink sink) {}

        @Override
        public List<ModelInfo> models() {
          return List.of();
        }

        @Override
        public String defaultModel() {
          return "m";
        }
      };
    }

    @Bean
    ObjectMapper objectMapper() {
      return new ObjectMapper();
    }
  }

  @Test
  void everyProtocolWires() {
    new ApplicationContextRunner()
        .withUserConfiguration(App.class)
        .withPropertyValues(
            "wire.enable.anthropic.controller=true",
            "wire.enable.openai.controller=true",
            "wire.enable.ollama.controller=true",
            "wire.enable.gemini.controller=true")
        .run(
            ctx ->
                assertThat(ctx)
                    .hasNotFailed()
                    .hasSingleBean(OpenAiController.class)
                    .hasSingleBean(OllamaController.class)
                    .hasSingleBean(GeminiController.class)
                    .hasSingleBean(AnthropicService.class)
                    .hasSingleBean(OpenAiErrorAdvice.class)
                    .hasSingleBean(AnthropicErrorAdvice.class)
                    .hasSingleBean(SharedController.class));
  }

  @Test
  void disabledProtocolsLeaveNoControllersOrAdvice() {
    new ApplicationContextRunner()
        .withUserConfiguration(App.class)
        .run(
            ctx ->
                assertThat(ctx)
                    .hasNotFailed()
                    .doesNotHaveBean(OpenAiController.class)
                    .doesNotHaveBean(OpenAiErrorAdvice.class)
                    .doesNotHaveBean(SharedController.class));
  }
}
