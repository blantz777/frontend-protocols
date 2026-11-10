package com.lantz.protocol.backend;

import java.util.List;

/**
 * The consuming application's embedding model, optional: without a bean of this type {@code POST
 * /v1/embeddings}, {@code /api/embed} and {@code /api/embeddings} answer 404.
 */
@FunctionalInterface
public interface EmbeddingBackend {

  /**
   * Embeds the inputs.
   *
   * @param model the model the client named ({@code ""} when none)
   * @param inputs the texts, never empty
   * @return one vector per input, in order
   */
  Embeddings embed(String model, List<String> inputs);
}
