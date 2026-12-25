import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

const source = readFileSync(
  new URL("../android/app/src/main/java/com/shouter/app/BrowserAutomationEngine.kt", import.meta.url),
  "utf8"
);
const start = source.indexOf("          const submissionScopeFor = (target) => {");
const endMarker = "\n          };";
const end = source.indexOf(endMarker, start) + endMarker.length;
assert.ok(start >= 0 && end > start, "snapshot submissionScopeFor must remain extractable for DOM fixtures");
const declaration = source.slice(start, end);
const body = { tagName: "BODY", parentElement: null, contains: () => false };
const getResolver = (composerRoots, sendControls) =>
  new Function("composerRoots", "sendControls", "selectorFor", "document",
    declaration + "; return submissionScopeFor;"
  )(composerRoots, sendControls, node => "#" + (node.id || node.tagName.toLowerCase()), { body });

class FixtureNode {
  constructor(tagName, attrs = {}, parent = null, form = null) {
    this.tagName = tagName.toUpperCase();
    this.attrs = attrs;
    this.id = attrs.id || "";
    this.parentElement = parent;
    this.form = form;
    if (parent) (parent.children ||= []).push(this);
  }
  getAttribute(name) { return this.attrs[name] || ""; }
  contains(other) {
    for (let node = other; node; node = node.parentElement) if (node === this) return true;
    return false;
  }
  closest(selector) {
    if (selector !== "form") return null;
    for (let node = this; node; node = node.parentElement) if (node.tagName === "FORM") return node;
    return null;
  }
}

const node = (tag, attrs, parent, form) => new FixtureNode(tag, attrs, parent, form);

test("ordinary app root cannot pair a composer with an unrelated Send", () => {
  const app = node("div", { id: "chat-composer" }, body);
  const composer = node("textarea", { role: "textbox" }, app);
  const unrelatedSend = node("button", { "aria-label": "Send" }, app);
  const resolve = getResolver([composer], [unrelatedSend]);
  assert.deepEqual(resolve(composer), { selector: "", kind: "" });
  assert.deepEqual(resolve(unrelatedSend), { selector: "", kind: "" });
});

test("bounded composer container pairs its own unique composer and Send", () => {
  const container = node("div", { id: "chat-composer", role: "group", "aria-label": "Chat composer" }, body);
  const composer = node("div", { role: "textbox" }, container);
  const send = node("button", { "aria-label": "Send" }, container);
  const resolve = getResolver([composer], [send]);
  assert.deepEqual(resolve(composer), { selector: "#chat-composer", kind: "composer-container" });
  assert.deepEqual(resolve(send), { selector: "#chat-composer", kind: "composer-container" });
});

test("nested composer boundary cannot borrow an outer sibling Send", () => {
  const outer = node("div", { id: "outer-composer", role: "group", "aria-label": "Chat composer" }, body);
  const inner = node("div", { id: "inner-composer", role: "group", "aria-label": "Message composer" }, outer);
  const composer = node("textarea", {}, inner);
  const innerSend = node("button", { "aria-label": "Send" }, inner);
  const outerSend = node("button", { "aria-label": "Send" }, outer);
  const resolve = getResolver([composer], [innerSend, outerSend]);
  assert.deepEqual(resolve(composer), { selector: "#inner-composer", kind: "composer-container" });
  assert.deepEqual(resolve(innerSend), { selector: "#inner-composer", kind: "composer-container" });
  assert.notDeepEqual(resolve(outerSend), resolve(composer));
});

test("nearest composer boundary without its own Send does not climb to broad wrapper", () => {
  const outer = node("div", { id: "outer-composer", role: "group", "aria-label": "Chat composer" }, body);
  const inner = node("div", { role: "group", "aria-label": "Message composer" }, outer);
  const composer = node("textarea", {}, inner);
  const outerSend = node("button", { "aria-label": "Send" }, outer);
  const resolve = getResolver([composer], [outerSend]);
  assert.deepEqual(resolve(composer), { selector: "", kind: "" });
  assert.deepEqual(resolve(outerSend), { selector: "#outer-composer", kind: "composer-container" });
});

test("multiple Send controls in a bounded container fail closed", () => {
  const container = node("div", { id: "chat-composer", role: "group", "aria-label": "Chat composer" }, body);
  const composer = node("textarea", {}, container);
  const sendA = node("button", { "aria-label": "Send" }, container);
  const sendB = node("button", { "aria-label": "Send" }, container);
  const resolve = getResolver([composer], [sendA, sendB]);
  assert.deepEqual(resolve(composer), { selector: "", kind: "" });
});

test("multiple composers in a bounded container fail closed", () => {
  const container = node("div", { id: "chat-composer", role: "group", "aria-label": "Chat composer" }, body);
  const composerA = node("textarea", {}, container);
  const composerB = node("textarea", {}, container);
  const send = node("button", { "aria-label": "Send" }, container);
  const resolve = getResolver([composerA, composerB], [send]);
  assert.deepEqual(resolve(composerA), { selector: "", kind: "" });
});

test("form-associated Send outside the form is paired by actual form ownership", () => {
  const form = node("form", { id: "message-form" }, body);
  const composer = node("textarea", {}, form);
  const externalSend = node("button", { "aria-label": "Send", form: "message-form" }, body, form);
  const resolve = getResolver([composer], [externalSend]);
  assert.deepEqual(resolve(composer), { selector: "#message-form", kind: "form" });
  assert.deepEqual(resolve(externalSend), { selector: "#message-form", kind: "form" });
});

test("form with multiple owned Send controls fails closed", () => {
  const form = node("form", { id: "message-form" }, body);
  const composer = node("textarea", {}, form);
  const sendA = node("button", { "aria-label": "Send A" }, form);
  const sendB = node("button", { "aria-label": "Send B" }, body, form);
  const resolve = getResolver([composer], [sendA, sendB]);
  assert.deepEqual(resolve(composer), { selector: "", kind: "" });
});
