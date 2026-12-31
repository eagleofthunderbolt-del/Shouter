package com.shouter.app

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Random

class BrowserComposerCandidateResolverTest {
    @Test
    fun preservesEligibilitySearchExclusionAndFirstRootOrdering() {
        val controls = listOf(
            control(selector = "#first", composerRootSelector = "#logical", ariaLabel = "Message"),
            control(selector = "#nested", composerRootSelector = "#logical", id = "chat-input"),
            control(selector = "#search", ariaLabel = "Search messages"),
            control(selector = "#second", composerRootSelector = "#other", placeholder = "Ask anything"),
            control(selector = "#hidden", ariaLabel = "Message", isVisible = false),
            control(selector = "#disabled", ariaLabel = "Message", enabled = false),
            control(selector = "#not-editable", ariaLabel = "Message", editable = false)
        )

        assertEquals(
            listOf("#first", "#second"),
            resolveBrowserComposerCandidates(controls).map { it.selector }
        )
    }

    @Test
    fun blankRootSelectorsFallBackToSelectorsAndStillDeduplicate() {
        val controls = listOf(
            control(selector = "", composerRootSelector = "", ariaLabel = "Message"),
            control(selector = "#second", composerRootSelector = " ", ariaLabel = "Ask"),
            control(selector = "#second", composerRootSelector = "", ariaLabel = "Chat")
        )

        assertEquals(
            listOf("", "#second"),
            resolveBrowserComposerCandidates(controls).map { it.selector }
        )
    }

    @Test
    fun matchesPreviousResolverAcrossDeterministicRandomFixtures() {
        val random = Random(0x5E1A)
        val identityValues = listOf(
            "", " ", "\t", "Search", "SEARCH", "searching", "search-box",
            "message", "Message", "message-input", "prompt", "reply", "ask",
            "chat", "chat-input", "composer", "composer-root", "newchat",
            "xchatx", "foo_message_bar", "submit", "body", "\u2003", "İ", "MÉSSAGE"
        )
        val roles = listOf("", "textbox", "searchbox", "button", "TEXTBOX")
        val tags = listOf("", "INPUT", "TEXTAREA", "DIV", "input", "textarea")
        val inputTypes = listOf("", "text", "search", "email", "TEXT")
        val editableAttributes = listOf("", "true", "plaintext-only", "false", "TRUE")
        val selectors = listOf("", " ", "#one", "#two", "#three", "root")

        repeat(5_000) {
            val controls = List(random.nextInt(45)) { index ->
                control(
                    selector = selectors[random.nextInt(selectors.size)] + "-$index",
                    tag = tags[random.nextInt(tags.size)],
                    tagName = tags[random.nextInt(tags.size)],
                    role = roles[random.nextInt(roles.size)],
                    inputType = inputTypes[random.nextInt(inputTypes.size)],
                    contenteditableAttribute = editableAttributes[random.nextInt(editableAttributes.size)],
                    ariaLabel = identityValues[random.nextInt(identityValues.size)],
                    placeholder = identityValues[random.nextInt(identityValues.size)],
                    title = identityValues[random.nextInt(identityValues.size)],
                    id = identityValues[random.nextInt(identityValues.size)],
                    name = identityValues[random.nextInt(identityValues.size)],
                    dataTestId = identityValues[random.nextInt(identityValues.size)],
                    composerRootSelector = selectors[random.nextInt(selectors.size)],
                    enabled = random.nextBoolean(),
                    isVisible = random.nextBoolean(),
                    editable = random.nextBoolean(),
                    contentEditable = random.nextBoolean()
                )
            }
            assertEquals(
                "Fixture $it",
                legacyResolveBrowserComposerCandidates(controls),
                resolveBrowserComposerCandidates(controls)
            )
        }
    }

    private fun legacyResolveBrowserComposerCandidates(
        controls: List<BrowserControl>
    ): List<BrowserControl> {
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
            if ((tag == "INPUT" && inputType == "search") || role == "searchbox") {
                return@filter false
            }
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

    private fun control(
        selector: String = "#composer",
        tag: String = "TEXTAREA",
        role: String = "",
        placeholder: String = "",
        type: String = "",
        enabled: Boolean = true,
        editable: Boolean = true,
        contentEditable: Boolean = false,
        ariaLabel: String = "",
        title: String = "",
        id: String = "",
        name: String = "",
        dataTestId: String = "",
        tagName: String = tag,
        inputType: String = type,
        contenteditableAttribute: String = "",
        composerRootSelector: String = "",
        isVisible: Boolean = true
    ) = BrowserControl(
        tag = tag,
        role = role,
        label = "",
        placeholder = placeholder,
        value = "",
        type = type,
        selector = selector,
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
        tagName = tagName,
        inputType = inputType,
        contenteditableAttribute = contenteditableAttribute,
        composerRootSelector = composerRootSelector,
        isVisible = isVisible
    )
}
