package com.shouter.app

/**
 * ChatGPT in Via Browser. Uses the shared accessibility workflow while
 * keeping package recognition isolated from the Chrome web plugin.
 *
 * Send is clicked only when the shared profile finds one explicit Send label
 * in the refreshed Via Browser accessibility tree.
 */
class ViaBrowserProfile : AccessibilityAppProfile("mark.via.gp")
