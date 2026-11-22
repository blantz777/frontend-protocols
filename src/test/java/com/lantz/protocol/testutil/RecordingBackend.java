package com.lantz.protocol.testutil;

import com.lantz.protocol.backend.ChatBackend;
import com.lantz.protocol.backend.ChatRequest;
import com.lantz.protocol.backend.ChatSink;
import com.lantz.protocol.backend.ModelInfo;
import java.util.ArrayList;
import java.util.List;

/** A backend that records each request and answers with a fixed text. */
public final class RecordingBackend implements ChatBackend {

  /** The requests received, in order. */
  public final List<ChatRequest> requests = new ArrayList<>();

  /** The end event sent after the answer, if any (token counts). */
  public com.lantz.protocol.backend.ChatEvent.Done done;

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
