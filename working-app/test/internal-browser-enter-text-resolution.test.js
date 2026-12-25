import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

const source = readFileSync(
  new URL("../android/app/src/main/java/com/shouter/app/BrowserAutomationEngine.kt", import.meta.url),
  "utf8"
);
const marker = "val targetResolution = if (preferVisibleMatch) {";
const markerAt = source.indexOf(marker);
const quoteStart = source.indexOf('"""', markerAt) + 3;
const quoteEnd = source.indexOf('""".trimIndent()', quoteStart);
assert.ok(markerAt >= 0 && quoteStart >= 3 && quoteEnd > quoteStart,
  "production ChatGPT target-resolution block must remain extractable");
const targetResolution = source.slice(quoteStart, quoteEnd)
  .replaceAll("$quotedSelector", '"textarea"')
  .replace(/^\s{12}/gm, "");

class ElementFixture {
  constructor(tagName, attrs = {}, parent = null, visible = true) {
    this.tagName = tagName.toUpperCase();
    this.attrs = attrs;
    this.parentElement = parent;
    this.isConnected = true;
    this.disabled = false;
    this.value = "";
    this.visible = visible;
  }
  getAttribute(name) { return this.attrs[name] ?? null; }
  matches(selector) {
    return selector.split(",").some(part => {
      const normalized = part.trim();
      if (normalized === '[contenteditable="true"]') return this.getAttribute("contenteditable") === "true";
      if (normalized === '[contenteditable="plaintext-only"]') return this.getAttribute("contenteditable") === "plaintext-only";
      if (normalized === '[role="textbox"]') return this.getAttribute("role") === "textbox";
      return false;
    });
  }
  getBoundingClientRect() { return this.visible ? { width: 240, height: 44 } : { width: 0, height: 0 }; }
}

const body = new ElementFixture("body");
const runResolution = elements => {
  const document = {
    body,
    querySelectorAll: () => elements
  };
  const window = {
    getComputedStyle: element => ({
      display: element.visible ? "block" : "none",
      visibility: element.visible ? "visible" : "hidden",
      opacity: "1"
    })
  };
  const location = { hostname: "chatgpt.com" };
  const runner = new Function("document", "window", "location", `
    const fail = reason => "fail:" + reason;
    ${targetResolution}
    return el ? "ok:target_resolved" : "fail:no_target";
  `);
  return runner(document, window, location);
};

test("one visible Ask ChatGPT composer ignores hidden attachment inputs and returns structured result", () => {
  const composer = new ElementFixture("div", {
    role: "textbox",
    contenteditable: "true",
    "aria-label": "Ask ChatGPT"
  }, body, true);
  const hiddenAttachments = Array.from({ length: 4 }, () =>
    new ElementFixture("input", { type: "file" }, body, false));
  assert.doesNotThrow(() => {
    assert.equal(runResolution([composer, ...hiddenAttachments]), "ok:target_resolved");
  });
});

test("nested editable descendants collapse to one logical composer root", () => {
  const composer = new ElementFixture("div", {
    contenteditable: "true",
    role: "textbox",
    "aria-label": "Ask ChatGPT"
  }, body, true);
  const nestedTextbox = new ElementFixture("div", {
    role: "textbox",
    "aria-label": "Ask ChatGPT"
  }, composer, true);
  assert.equal(runResolution([composer, nestedTextbox]), "ok:target_resolved");
});

test("two distinct visible composers fail closed with a structured result", () => {
  const first = new ElementFixture("div", {
    contenteditable: "true", role: "textbox", "aria-label": "Ask ChatGPT"
  }, body, true);
  const second = new ElementFixture("div", {
    contenteditable: "true", role: "textbox", "aria-label": "Ask ChatGPT"
  }, body, true);
  assert.equal(runResolution([first, second]), "fail:ambiguous_live_composer");
});
