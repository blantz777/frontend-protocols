package com.lantz.protocol.backend;

/**
 * A model the backend offers, as listed by {@code GET /v1/models} and {@code GET /api/tags}.
 *
 * @param id the model id clients send back in {@code model}
 * @param description a human-readable description
 */
public record ModelInfo(String id, String description) {}
