import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

const source = readFileSync(
  new URL("../android/app/src/main/java/com/shouter/app/ShouterAccessibilityService.kt", import.meta.url),
  "utf8"
);

test("AccessibilityService interruption cancels transient external work and records retained commands", () => {
  const start = source.indexOf("override fun onInterrupt()");
  const end = source.indexOf("\n    override fun onDestroy()", start);
  assert.ok(start >= 0 && end > start, "AccessibilityService interruption handler must exist");
  const handler = source.slice(start, end);

  assert.match(handler, /cancelAllExternalWork\(\)/);
  assert.match(handler, /super\.onInterrupt\(\)/);
  assert.match(handler, /deferred commands retained/);
});

test("interrupt cleanup cancels AutoFollow and delayed recovery callbacks without deleting queued commands", () => {
  const start = source.indexOf("private fun cancelAllExternalWork()");
  const end = source.indexOf("\n    }", start);
  assert.ok(start >= 0 && end > start, "shared external-work cancellation path must exist");
  const cleanup = source.slice(start, end);

  assert.match(cleanup, /autoFollow\.cancel\(\)/);
  assert.match(cleanup, /contextRecoveryCallbacks\.clear\(\)/);
  assert.doesNotMatch(cleanup, /pendingRecoveryCommands\.clear\(\)/);
  assert.doesNotMatch(cleanup, /handledIds\.clear\(\)/);
});
