package dev.minebot.task;

import dev.minebot.bot.BotId;
import java.util.UUID;

public record Ticket(BotId bot, long session, long revision, UUID requestId) {}
