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

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Verifies that {@link SharedController} (which serves {@code GET /v1/models}) actually registers
 * as a bean when a wire protocol is enabled. Regression guard for the bug where
 * {@code @ConditionalOnMissingBean(SharedController.class)} on this component-scanned controller
 * suppressed its own registration, breaking Claude Code's model listing.
 */
class SharedControllerRegistrationTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner().withUserConfiguration(SharedController.class);

  @Test
  void registersWhenAnthropicEnabled() {
    runner
        .withPropertyValues("wire.enable.anthropic.controller=true")
        .run(ctx -> assertThat(ctx).hasSingleBean(SharedController.class));
  }

  @Test
  void registersWhenOpenAiEnabled() {
    runner
        .withPropertyValues("wire.enable.openai.controller=true")
        .run(ctx -> assertThat(ctx).hasSingleBean(SharedController.class));
  }

  @Test
  void notRegisteredWhenBothDisabled() {
    runner.run(ctx -> assertThat(ctx).doesNotHaveBean(SharedController.class));
  }
}
