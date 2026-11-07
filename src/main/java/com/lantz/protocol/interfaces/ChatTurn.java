package com.lantz.protocol.interfaces;

/**
 * One earlier turn of a conversation as the client sent it.
 *
 * @param role {@code "user"} or {@code "assistant"}
 * @param text the turn's text (image parts reduced to their text)
 */
public record ChatTurn(String role, String text) {}
