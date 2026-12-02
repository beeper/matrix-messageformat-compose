package com.beeper.android.messageformat

import kotlin.test.Test
import kotlin.test.assertEquals

class WebLinkUrlTest {
    @Test
    fun hostWithPortIsNotAScheme() {
        assertEquals("http://example.com:8080/path", webLinkUrl("example.com:8080/path"))
        assertEquals("http://example.com:8080", webLinkUrl("example.com:8080"))
        assertEquals("http://example.com", webLinkUrl("example.com"))
        assertEquals("https://example.com:8080/path", webLinkUrl("https://example.com:8080/path"))
        assertEquals("mailto:a@example.com", webLinkUrl("mailto:a@example.com"))
        assertEquals("tel:12345", webLinkUrl("tel:12345"))
        assertEquals("com.example.app:open", webLinkUrl("com.example.app:open"))
    }
}
