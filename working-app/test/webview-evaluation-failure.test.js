import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

const source = readFileSync(
  new URL("../android/app/src/main/java/com/shouter/app/BrowserAutomationEngine.kt", import.meta.url),
  "utf8"
);

test("all BrowserAutomationEngine JavaScript evaluations use the failure-safe delivery path", () => {
  const directCalls = source.match(/webView\.evaluateJavascript\(/g) || [];
  assert.equal(directCalls.length, 1, "only the shared safe wrapper should call WebView.evaluateJavascript");
  assert.match(source, /private fun evaluateJavascriptSafely\(/);
  assert.match(source, /deliverWebViewEvaluation\(/);
  assert.match(source, /evaluateJavascriptSafely\(webView, snapshotScript\)/);
  assert.match(source, /evaluateJavascriptSafely\(webView, guardedScript\)/);
  assert.match(source, /evaluateJavascriptSafely\(webView, script\)/);
});
