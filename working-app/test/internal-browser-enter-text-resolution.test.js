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
  .replace(/^\\s{12}/gm, "")
  .trim();
const scriptMarker = 'val script = """';
const enterTextAt = source.indexOf("fun enterText(");
const scriptAt = source.indexOf(scriptMarker, enterTextAt);
const scriptStart = scriptAt + scriptMarker.length;
const scriptEnd = source.indexOf('""".trimIndent()', scriptStart);
assert.ok(scriptAt >= 0 && scriptEnd > scriptStart, "complete production enterText script must remain extractable");
const completeScript = source.slice(scriptStart, scriptEnd)
  .replace("$targetResolution", targetResolution)
  .replaceAll("$quotedValue", JSON.stringify("wake up test"))
  .replaceAll("$quotedSelector", '"textarea"')
  .replace(/^\\s{12}/gm, "")
  .trim();

class ElementFixture {
  constructor(tagName, attrs = {}, parent = null, visible = true) {
    this.tagName = tagName.toUpperCase();
    this.attrs = attrs;
    this.parentElement = parent;
    this.isConnected = true;
    this.disabled = false;
    this.value = "";
    this.innerText = "";
    this.textContent = "";
    this.visible = visible;
    this.isContentEditable = attrs.contenteditable === "true";
    this.throwOnFocus = false;
    if (parent) (parent.children ||= []).push(this);
  }
  getAttribute(name) { return this.attrs[name] ?? null; }
  setAttribute(name, value) { this.attrs[name] = value; }
  matches(selector) {
    return selector.split(",").some(part => {
      const normalized = part.trim();
      if (normalized === '[contenteditable="true"]') return this.getAttribute("contenteditable") === "true";
      if (normalized === '[contenteditable="plaintext-only"]') return this.getAttribute("contenteditable") === "plaintext-only";
      if (normalized === '[role="textbox"]') return this.getAttribute("role") === "textbox";
      return false;
    });
  }
  contains(other) {
    for (let current = other; current; current = current.parentElement) if (current === this) return true;
    return false;
  }
  focus() {
    if (this.throwOnFocus) throw new TypeError("fixture focus failure");
    if (this.onFocus) this.onFocus();
  }
  getClientRects() { return this.visible ? [{ width: 240, height: 44 }] : []; }
  getBoundingClientRect() { return this.visible ? { width: 240, height: 44 } : { width: 0, height: 0 }; }
  dispatchEvent() { return true; }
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

const runCompleteInsertion = (composer, elements, options = {}) => {
  const document = {
    body,
    activeElement: body,
    querySelectorAll: () => elements,
    createRange: () => ({
      selectNodeContents() {},
      deleteContents() {},
      insertNode() {},
      collapse() {}
    }),
    createTextNode: text => ({ textContent: text }),
    execCommand: (_command, _showUi, text) => {
      if (options.execCommandBehavior) return options.execCommandBehavior(composer, text);
      composer.innerText = text;
      composer.textContent = text;
      return true;
    }
  };
  composer.onFocus = () => { document.activeElement = composer; };
  const selection = { removeAllRanges() {}, addRange() {} };
  const window = {
    getComputedStyle: element => ({
      display: element.visible ? "block" : "none",
      visibility: element.visible ? "visible" : "hidden",
      opacity: "1"
    }),
    getSelection: () => selection
  };
  const location = { hostname: "chatgpt.com" };
  const InputEvent = class { constructor(type, init) { this.type = type; this.init = init; } };
  const Event = class { constructor(type, init) { this.type = type; this.init = init; } };
  const textareaPrototype = {};
  const inputPrototype = {};
  const nativeSetter = options.nativeValueSetter || (value => value);
  Object.defineProperty(textareaPrototype, "value", {
    set(value) { composer.value = nativeSetter(value); }
  });
  Object.defineProperty(inputPrototype, "value", {
    set(value) { composer.value = nativeSetter(value); }
  });
  const runner = new Function(
    "document", "window", "location", "HTMLTextAreaElement", "HTMLInputElement", "InputEvent", "Event",
    "return " + completeScript + ";"
  );
  return runner(
    document, window, location,
    { prototype: textareaPrototype }, { prototype: inputPrototype },
    InputEvent, Event
  );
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


test("complete production insertion script returns structured success for the visible Ask ChatGPT composer", () => {
  const composer = new ElementFixture("div", {
    role: "textbox",
    contenteditable: "true",
    "aria-label": "Ask ChatGPT"
  }, body, true);
  const hiddenAttachments = Array.from({ length: 4 }, () =>
    new ElementFixture("input", { type: "file" }, body, false));
  const result = runCompleteInsertion(composer, [composer, ...hiddenAttachments]);
  assert.equal(result, "ok:contenteditable_dom|stage=verified|focus=1");
  assert.equal(JSON.parse(JSON.stringify(result)), result);
});

test("complete production insertion script converts thrown focus errors into structured failures", () => {
  const composer = new ElementFixture("div", {
    role: "textbox",
    contenteditable: "true",
    "aria-label": "Ask ChatGPT"
  }, body, true);
  composer.throwOnFocus = true;
  const result = runCompleteInsertion(composer, [composer]);
  assert.equal(result, "fail:javascript_exception_TypeError|stage=focus|focus=0");
  assert.equal(JSON.parse(JSON.stringify(result)), result);
});


test("contenteditable text with an expected substring plus extra prefix or suffix is rejected", () => {
  const composer = new ElementFixture("div", {
    role: "textbox",
    contenteditable: "true",
    "aria-label": "Ask ChatGPT"
  }, body, true);
  composer.innerText = "prefix wake up test suffix";
  composer.textContent = composer.innerText;
  const result = runCompleteInsertion(composer, [composer], {
    execCommandBehavior: () => true
  });
  assert.equal(result, "fail:contenteditable_verification_failed|stage=verification|focus=1");
});

test("native text control with an expected substring plus extra prefix or suffix is rejected", () => {
  const composer = new ElementFixture("textarea", {
    role: "textbox",
    placeholder: "Message"
  }, body, true);
  const result = runCompleteInsertion(composer, [composer], {
    nativeValueSetter: value => "prefix " + value + " suffix"
  });
  assert.equal(result, "fail:native_value_verification_failed|stage=verification|focus=1");
});
