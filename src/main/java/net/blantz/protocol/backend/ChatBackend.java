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

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Optional;

/**
 * The one seam between the wire protocols and the application that answers chats.
 *
 * <p>Every protocol service decodes its request into a {@link ChatRequest}, calls {@link #chat},
 * and encodes the {@link ChatEvent}s it receives in its own wire format. Everything that decides
 * <em>what</em> the answer is — routing, model choice, memory, tools, every LLM call — lives behind
 * this interface; the library only translates.
 */
public interface ChatBackend {

  /**
   * Answers a request, handing the answer to {@code sink} as it is produced. Blocks until the
   * answer is complete.
   *
   * <p>A failure may be reported as a {@link ChatEvent.Error} or thrown; either reaches the client
   * in its protocol's error shape. When the client goes away {@code sink} throws {@link
   * ClientDisconnectedException}; let it propagate so generation stops.
   *
   * @param request the decoded request
   * @param sink receives the answer
   */
  void chat(ChatRequest request, ChatSink sink);

  /**
   * The models to advertise ({@code GET /v1/models}, {@code GET /api/tags}).
   *
   * @return the models, in display order
   */
  List<ModelInfo> models();

  /**
   * The model to name in a response when the request named none.
   *
   * @return the default model's name
   */
  String defaultModel();

  /**
   * Lets the backend answer a request whose raw body must reach a model unchanged (e.g. images for
   * a vision model), returning the provider's response verbatim. Only the OpenAI protocol asks.
   *
   * @param request the decoded request ({@link ChatRequest#rawBody()} holds the original body)
   * @return the raw response, or empty to answer through {@link #chat}
   */
  default Optional<JsonNode> passthrough(final ChatRequest request) {
    return Optional.empty();
  }
}
