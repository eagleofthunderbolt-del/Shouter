package com.shouter.app

/**
 * Claude Android app profile. It uses the shared native-app accessibility
 * workflow and explicit Send detection; ambiguous controls are never clicked.
 */
class ClaudeAndroidProfile : AccessibilityAppProfile("com.anthropic.claude")
