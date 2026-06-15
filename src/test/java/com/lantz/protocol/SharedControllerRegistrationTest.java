package com.lantz.protocol;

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
