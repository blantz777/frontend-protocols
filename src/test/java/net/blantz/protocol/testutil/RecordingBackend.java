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
package net.blantz.protocol.testutil;

import java.util.ArrayList;
import java.util.List;
import net.blantz.protocol.backend.ChatBackend;
import net.blantz.protocol.backend.ChatRequest;
import net.blantz.protocol.backend.ChatSink;
import net.blantz.protocol.backend.ModelInfo;

/** A backend that records each request and answers with a fixed text. */
public final class RecordingBackend implements ChatBackend {

  /** The requests received, in order. */
  public final List<ChatRequest> requests = new ArrayList<>();

  /** The end event sent after the answer, if any (token counts). */
  public net.blantz.protocol.backend.ChatEvent.Done done;

  private final String answer;
  private List<ModelInfo> models = List.of();

  /**
   * Creates the backend.
   *
   * @param answer the text every chat is answered with
   */
  public RecordingBackend(final String answer) {
    this.answer = answer;
  }

  /** Sets the models listed. */
  public RecordingBackend models(final List<ModelInfo> list) {
    this.models = list;
    return this;
  }

  /** The most recent request. */
  public ChatRequest last() {
    return requests.get(requests.size() - 1);
  }

  @Override
  public void chat(final ChatRequest request, final ChatSink sink) {
    requests.add(request);
    sink.text(answer);
    if (done != null) sink.accept(done);
  }

  @Override
  public List<ModelInfo> models() {
    return models;
  }

  @Override
  public String defaultModel() {
    return "default-model";
  }
}
