import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

const source = readFileSync(
  new URL("../android/app/src/main/java/com/shouter/app/BrowserAutomationEngine.kt", import.meta.url),
  "utf8"
);
const startMarker = "const collectControlCandidates = (elements, isVisible, isNewChatCandidate) => {";
const endMarker = "\n          const candidates = collectControlCandidates";
const start = source.indexOf(startMarker);
const end = source.indexOf(endMarker, start);
assert.ok(start >= 0 && end > start,
  "production bounded candidate collector must remain extractable for equivalence tests");
const declaration = source.slice(start, end).trim().replace(/;$/, "");
const collect = new Function(declaration + "; return collectControlCandidates;")();

const referenceSelect = (elements, isVisible, isNewChatCandidate) => {
  const candidates = Array.from(elements).filter(isVisible);
  const prioritized = candidates.filter(isNewChatCandidate);
  const prioritizedSet = new Set(prioritized);
  const ordered = prioritized.concat(candidates.filter(element => !prioritizedSet.has(element)));
  return Array.from(new Set(ordered)).slice(0, 320);
};

test("production collector preserves New Chat priority and document order", () => {
  const elements = [
    { id: 0, visible: true, priority: false },
    { id: 1, visible: false, priority: true },
    { id: 2, visible: true, priority: true },
    { id: 3, visible: true, priority: false },
    { id: 4, visible: true, priority: true },
    { id: 5, visible: false, priority: false }
  ];
  const calls = [];
  const actual = collect(elements, element => element.visible, element => {
    calls.push(element.id);
    return element.priority;
  });
  assert.deepEqual(actual.map(element => element.id), [2, 4, 0, 3]);
  assert.deepEqual(calls, [0, 2, 3, 4]);
});

test("production collector caps retained references at the existing 320-control output", () => {
  const elements = Array.from({ length: 2000 }, (_, id) => ({
    id, visible: true, priority: id % 2 === 0
  }));
  const calls = [];
  const actual = collect(elements, () => true, element => {
    calls.push(element.id);
    return element.priority;
  });
  assert.equal(actual.length, 320);
  assert.deepEqual(actual.map(element => element.id), Array.from({ length: 320 }, (_, i) => i * 2));
  assert.equal(calls.length, elements.length,
    "priority classification must still run for every visible candidate");
});

test("production collector matches the previous ordering across 20,000 deterministic fixtures", () => {
  let seed = 0xC0FFEE;
  const random = () => {
    seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0;
    return seed / 4294967296;
  };

  for (let fixture = 0; fixture < 20000; fixture++) {
    const count = Math.floor(random() * 2000);
    const elements = Array.from({ length: count }, (_, id) => ({
      id,
      visible: random() < 0.8,
      priority: random() < 0.1
    }));
    const oldCalls = [];
    const newCalls = [];
    const isVisible = element => element.visible;
    const oldPriority = element => {
      oldCalls.push(element.id);
      return element.priority;
    };
    const newPriority = element => {
      newCalls.push(element.id);
      return element.priority;
    };

    const expected = referenceSelect(elements, isVisible, oldPriority);
    const actual = collect(elements, isVisible, newPriority);
    assert.deepEqual(actual, expected, "selected elements differ in fixture " + fixture);
    assert.deepEqual(newCalls, oldCalls,
      "priority predicate call order differs in fixture " + fixture);
    assert.ok(actual.length <= 320);
  }
});

test("production snapshot no longer materializes all visible controls or deduplicates an already-unique querySelectorAll result", () => {
  assert.match(source,
    /collectControlCandidates\(\s*document\.querySelectorAll\(selectorList\), visible, isNewChatCandidate\s*\)/);
  assert.doesNotMatch(source,
    /Array\.from\(document\.querySelectorAll\(selectorList\)\)\.filter\(visible\)/);
  assert.doesNotMatch(source, /new Set\(ordered\)/);
});
