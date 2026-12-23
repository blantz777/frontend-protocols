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
