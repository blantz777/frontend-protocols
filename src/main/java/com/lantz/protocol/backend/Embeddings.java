package com.lantz.protocol.backend;

import java.util.List;

/**
 * The vectors for a batch of inputs, in input order.
 *
 * @param model the model that made them
 * @param vectors one vector per input
 * @param promptTokens the tokens the inputs used, or 0 when unknown
 */
public record Embeddings(String model, List<float[]> vectors, int promptTokens) {

  /** Defensive copy of the list (the vectors themselves are not copied). */
  public Embeddings {
    vectors = List.copyOf(vectors);
  }
}
