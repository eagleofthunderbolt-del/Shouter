# Shouter Command Format

## Purpose

Every command carries its own ID. Shouter uses that ID to recognize whether it has already acted on that command.

This avoids trying to infer command identity from the surrounding ChatGPT comment.

## Format

Use a UUID v4 as the command ID.

```text
//Shouter-ImDeactivating id=550e8400-e29b-41d4-a716-446655440000
//Shouter-NotifyButContinue id=550e8400-e29b-41d4-a716-446655440001 (message)
//Shouter-NotifyOwner id=550e8400-e29b-41d4-a716-446655440002 (message)
```

The examples show the format only. Every separately issued command must receive a newly generated ID.

## Rules

1. The AI generating a command creates a new UUID v4 for every separate command.
2. Re-observing the same command must preserve its original ID.
3. Two separate commands must have different IDs, even when their command type and message are identical.
4. The ID is part of the command, not part of the message.
5. A command without a valid ID is not a valid Shouter command.
6. IDs are compared exactly. Command text and message text are not used to decide whether two commands are the same occurrence.

## Occurrence examples

Same command seen repeatedly:

```text
//Shouter-NotifyOwner id=550e8400-e29b-41d4-a716-446655440002 (Stop)
```

Every observation carries the same ID, so Shouter handles it once.

Two separate commands with identical meaning:

```text
//Shouter-NotifyOwner id=550e8400-e29b-41d4-a716-446655440002 (Stop)
//Shouter-NotifyOwner id=550e8400-e29b-41d4-a716-446655440003 (Stop)
```

The IDs differ, so Shouter handles both.

## Message parsing

For commands that carry a message, the parser reads the text inside the command's outer parentheses. The message may contain ordinary punctuation. The command must occupy a distinct line so it can be found without confusing ordinary prose with a command.

## Current limitation

The ID approach depends on the AI producing a fresh ID for every separate command and retaining the same ID when the same command is repeated in the conversation. Shouter cannot correct an AI that reuses an ID for a genuinely new command.
