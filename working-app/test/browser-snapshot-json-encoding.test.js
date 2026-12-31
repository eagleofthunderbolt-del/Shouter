import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

const source = readFileSync(
  new URL("../android/app/src/main/java/com/shouter/app/BrowserAutomationEngine.kt", import.meta.url),
  "utf8"
);
const start = source.indexOf("private val snapshotScript");
const end = source.indexOf('""".trimIndent()', start);
assert.ok(start >= 0 && end > start, "snapshot script must remain present");
const snapshotScript = source.slice(start, end);

test("snapshot script returns a plain object for WebView's single JSON serialization", () => {
  assert.match(snapshotScript, /return\s+\{\s*title:/);
  assert.doesNotMatch(snapshotScript, /JSON\.stringify\s*\(/);
  assert.match(source, /parseBrowserSnapshotRoot\(raw\)/);
});
