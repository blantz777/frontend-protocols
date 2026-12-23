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
package net.blantz.protocol.backend;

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
