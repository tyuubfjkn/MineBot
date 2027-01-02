package dev.minebot.command;

/** A selector and plain message for the in-process intent classifier. */
public record Envelope(String selector, String message) {}
