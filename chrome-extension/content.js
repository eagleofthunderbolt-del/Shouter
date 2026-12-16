(() => {
  let enabled = false;
  let observer = null;
  let debounceTimer = null;
  let lastText = "";

  const ASSISTANT_SELECTOR = '[data-message-author-role="assistant"]';
  const MAX_CAPTURE_CHARS = 20000;

  function collectAssistantText() {
    const nodes = Array.from(document.querySelectorAll(ASSISTANT_SELECTOR));
    const text = nodes
      .map((node) => (node.innerText || node.textContent || "").trim())
      .filter(Boolean)
      .join("\n\n");
    return text.slice(-MAX_CAPTURE_CHARS);
  }

  function publishSnapshot() {
    if (!enabled) return;
    const text = collectAssistantText();
    if (!text || text === lastText) return;
    lastText = text;

    // The background deliberately discards response text. The web DOM alone
    // cannot prove generation completion or that a command is terminal.
    chrome.runtime.sendMessage({
      type: "SHOUTER_WEB_OBSERVATION",
      text,
      responseCompletion: "AMBIGUOUS",
      terminalFinality: "AMBIGUOUS"
    }).catch(() => {});
  }

  function scheduleSnapshot() {
    if (!enabled) return;
    clearTimeout(debounceTimer);
    debounceTimer = setTimeout(publishSnapshot, 180);
  }

  function setEnabled(next) {
    enabled = Boolean(next);
    if (observer) observer.disconnect();
    observer = null;
    clearTimeout(debounceTimer);

    if (enabled) {
      lastText = "";
      observer = new MutationObserver(scheduleSnapshot);
      observer.observe(document.documentElement, {
        subtree: true,
        childList: true,
        characterData: true
      });
      publishSnapshot();
    }
    return enabled;
  }

  chrome.runtime.onMessage.addListener((message, _sender, sendResponse) => {
    if (message?.type === "SHOUTER_SET_ENABLED") {
      sendResponse({ enabled: setEnabled(message.enabled) });
      return true;
    }
    if (message?.type === "SHOUTER_GET_STATE") {
      sendResponse({ enabled });
      return true;
    }
    return false;
  });
})();
