package com.shouter.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserSnapshotJsonTest {
    @Test fun parsesDirectWebViewObjectResult() {
        val root = parseBrowserSnapshotRoot(
            """{"title":"ChatGPT","url":"https://chatgpt.com/","visibleText":"hello","controls":[{"tag":"button"}]}"""
        )

        assertNotNull(root)
        assertEquals("ChatGPT", root?.optString("title"))
        assertEquals("https://chatgpt.com/", root?.optString("url"))
        assertEquals("hello", root?.optString("visibleText"))
        assertEquals(1, root?.optJSONArray("controls")?.length())
    }

    @Test fun continuesToParseLegacyStringWrappedResult() {
        val json = """{"title":"ChatGPT","controls":[]}"""
        val root = parseBrowserSnapshotRoot(JSONObject.quote(json))

        assertNotNull(root)
        assertEquals("ChatGPT", root?.optString("title"))
        assertEquals(0, root?.optJSONArray("controls")?.length())
    }

    @Test fun rejectsNullMalformedAndNonObjectResults() {
        assertNull(parseBrowserSnapshotRoot(null))
        assertNull(parseBrowserSnapshotRoot(""))
        assertNull(parseBrowserSnapshotRoot("null"))
        assertNull(parseBrowserSnapshotRoot("not-json"))
        assertNull(parseBrowserSnapshotRoot("[1,2,3]"))
    }
}
