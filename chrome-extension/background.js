let lastObservationAt = 0;
let lastObservedLength = 0;

chrome.runtime.onMessage.addListener((message, _sender, sendResponse) => {
  if (message?.type !== "SHOUTER_WEB_OBSERVATION") return false;

  // Never persist or forward captured response text. Retain only diagnostic
  // metadata and keep both contract dispositions explicitly ambiguous.
  lastObservationAt = Date.now();
  lastObservedLength = Math.min(String(message.text || "").length, 20000);
  chrome.action.setBadgeText({ text: "?" });
  chrome.action.setBadgeBackgroundColor({ color: "#8a6d3b" });
  sendResponse({
    observed: true,
    responseCompletion: "AMBIGUOUS",
    terminalFinality: "AMBIGUOUS",
    capturedCharacters: lastObservedLength,
    observedAt: lastObservationAt
  });
  return true;
});

chrome.runtime.onInstalled.addListener(() => {
  chrome.action.setBadgeText({ text: "" });
});
