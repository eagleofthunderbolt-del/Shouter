package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class BrowserComposerResolutionAllocationTest {
    private fun control(
        index: Int,
        tag: String = "TEXTAREA",
        role: String = "",
        ariaLabel: String = "",
        placeholder: String = "",
        title: String = "",
        id: String = "",
        name: String = "",
        dataTestId: String = "",
        root: String = "",
        enabled: Boolean = true,
        visible: Boolean = true,
        editable: Boolean = true,
        contentEditable: Boolean = false,
        contenteditableAttribute: String = "",
        inputType: String = ""
    ) = BrowserControl(
        tag = tag,
        role = role,
        label = "",
        placeholder = placeholder,
        value = "",
        type = inputType,
        selector = "selector-$index",
        enabled = enabled,
        editable = editable,
        contentEditable = contentEditable,
        href = "",
        top = 0.0,
        inContextPanel = false,
        ariaLabel = ariaLabel,
        title = title,
        id = id,
        name = name,
        dataTestId = dataTestId,
        tagName = tag,
        inputType = inputType,
        contenteditableAttribute = contenteditableAttribute,
        composerRootSelector = root,
        isVisible = visible
    )

    // Frozen reference to the pre-optimization selection semantics.
    private fun legacyResolve(controls: List<BrowserControl>): List<BrowserControl> {
        val logicalCandidates = controls.filter { control ->
            if (!control.enabled || !control.isVisible || !control.editable) return@filter false
            val tag = control.tagName.ifBlank { control.tag }.uppercase()
            val role = control.role.lowercase()
            val inputType = control.inputType.ifBlank { control.type }.lowercase()
            val contenteditable = control.contenteditableAttribute.lowercase()
            val supportedEditable = contenteditable == "true" || contenteditable == "plaintext-only" ||
                control.contentEditable || tag == "TEXTAREA" ||
                (tag == "INPUT" && (inputType.isBlank() || inputType == "text")) ||
                role == "textbox"
            if (!supportedEditable) return@filter false
            if ((tag == "INPUT" && inputType == "search") || role == "searchbox") return@filter false
            val identityFields = listOf(
                control.ariaLabel, control.placeholder, control.title,
                control.id, control.name, control.dataTestId
            ).filter(String::isNotBlank).joinToString(" ").lowercase()
            if (Regex("(^|[^a-z0-9])search([^a-z0-9]|$)").containsMatchIn(identityFields)) return@filter false
            val semanticIdentity = Regex("(^|[^a-z0-9])(message|prompt|reply|ask|chat)([^a-z0-9]|$)")
                .containsMatchIn(identityFields)
            val stableIdentifier = listOf(control.id, control.name, control.dataTestId)
                .filter(String::isNotBlank).joinToString(" ").lowercase()
            val hostIdentity = Regex("(^|[-_])(composer|chat-input|message-input|prompt-input)([-_]|$)")
                .containsMatchIn(stableIdentifier)
            semanticIdentity || hostIdentity
        }
        return logicalCandidates.distinctBy { it.composerRootSelector.ifBlank { it.selector } }
    }

    @Test
    fun preservesIdentityFilteringAndRootDeduplication() {
        val controls = listOf(
            control(0, ariaLabel = "Message"),
            control(1, tag = "INPUT", inputType = "search", ariaLabel = "Search messages"),
            control(2, role = "searchbox", ariaLabel = "Ask a question"),
            control(3, ariaLabel = "Chat", root = "shared-root"),
            control(4, id = "chat-input", root = "shared-root"),
            control(5, tag = "BUTTON", ariaLabel = "Message"),
            control(6, ariaLabel = "Reply", enabled = false),
            control(7, ariaLabel = "Prompt", visible = false),
            control(8, ariaLabel = "Ask", editable = false),
            control(9, contenteditableAttribute = "plaintext-only", ariaLabel = "Message")
        )
        assertEquals(legacyResolve(controls).map { it.selector }, resolveBrowserComposerCandidates(controls).map { it.selector })
        assertEquals(listOf("selector-0", "selector-3", "selector-9"),
            resolveBrowserComposerCandidates(controls).map { it.selector })
    }

    @Test
    fun optimizedResolverMatchesLegacyAcrossDeterministicRandomFixtures() {
        val random = Random(0x5E1A)
        val words = listOf("", "message", "prompt", "reply", "ask", "chat", "search", "composer",
            "chat-input", "new-chat", "other", "MESSAGE", "Search", "xchatx", "pre_prompt_post")
        val tags = listOf("TEXTAREA", "INPUT", "DIV", "BUTTON", "textarea", "input")
        val roles = listOf("", "textbox", "searchbox", "button", "TEXTBOX")
        repeat(10_000) { fixture ->
            val controls = List(random.nextInt(0, 24)) { index ->
                val root = if (random.nextInt(4) == 0) "root-${random.nextInt(5)}" else ""
                control(
                    index = fixture * 24 + index,
                    tag = tags.random(random),
                    role = roles.random(random),
                    ariaLabel = words.random(random),
                    placeholder = words.random(random),
                    title = words.random(random),
                    id = words.random(random),
                    name = words.random(random),
                    dataTestId = words.random(random),
                    root = root,
                    enabled = random.nextBoolean(),
                    visible = random.nextBoolean(),
                    editable = random.nextBoolean(),
                    contentEditable = random.nextBoolean(),
                    contenteditableAttribute = listOf("", "true", "plaintext-only", "false").random(random),
                    inputType = listOf("", "text", "search", "email").random(random)
                )
            }
            assertEquals("fixture=$fixture",
                legacyResolve(controls).map { it.selector },
                resolveBrowserComposerCandidates(controls).map { it.selector })
        }
    }
}
