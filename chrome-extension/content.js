(() => {
  let enabled = false;
  let observer = null;
  let debounceTimer = null;
  let lastText = "";
  let scrollContainer = null;
  let following = false;

  const ASSISTANT_SELECTOR = '[data-message-author-role="assistant"]';
  const MAX_CAPTURE_CHARS = 20000;
  const BOTTOM_TOLERANCE_PX = 24;

  function collectAssistantText() {
    const nodes = Array.from(document.querySelectorAll(ASSISTANT_SELECTOR));
    const text = nodes
      .map((node) => (node.innerText || node.textContent || "").trim())
      .filter(Boolean)
      .join("\n\n");
    return text.slice(-MAX_CAPTURE_CHARS);
  }

  function findScrollContainer() {
    const nodes = document.querySelectorAll(ASSISTANT_SELECTOR);
    const latest = nodes.length ? nodes[nodes.length - 1] : null;
    for (let element = latest; element && element !== document.documentElement; element = element.parentElement) {
      const overflowY = getComputedStyle(element).overflowY;
      if ((overflowY === "auto" || overflowY === "scroll") &&
          element.scrollHeight > element.clientHeight + 8) {
        return element;
      }
    }
    return document.scrollingElement || document.documentElement;
  }

  function isAtBottom(element) {
    return element.scrollTop + element.clientHeight >=
      element.scrollHeight - BOTTOM_TOLERANCE_PX;
  }

  function onViewportScroll() {
    if (!scrollContainer || !enabled) return;
    // Scrolling upward yields immediately. Returning to the bottom resumes.
    following = isAtBottom(scrollContainer);
  }

  function attachAutoFollow() {
    const nextContainer = findScrollContainer();
    if (nextContainer !== scrollContainer) {
      if (scrollContainer) scrollContainer.removeEventListener("scroll", onViewportScroll);
      const hadContainer = scrollContainer !== null;
      const wasFollowing = following;
      scrollContainer = nextContainer;
      following = hadContainer
        ? wasFollowing && isAtBottom(scrollContainer)
        : isAtBottom(scrollContainer);
      scrollContainer.addEventListener("scroll", onViewportScroll, { passive: true });
    }
  }

  function followOutputIfAllowed() {
    attachAutoFollow();
    if (following && scrollContainer) {
      scrollContainer.scrollTo({ top: scrollContainer.scrollHeight, behavior: "auto" });
    }
  }

  function publishSnapshot() {
    if (!enabled) return;
    followOutputIfAllowed();

    const text = collectAssistantText();
    if (!text || text === lastText) return;
    lastText = text;

    // This legacy candidate aggregates multiple assistant nodes and may truncate.
    // It does not yet provide designated-message scope or capture evidence.
    // Generation completion/finality is not required by the amended command contract.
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

    if (scrollContainer) scrollContainer.removeEventListener("scroll", onViewportScroll);
    scrollContainer = null;
    following = false;

    if (enabled) {
      lastText = "";
      attachAutoFollow();
      // Start following only if the Owner is already at the bottom.
      following = isAtBottom(scrollContainer);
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
