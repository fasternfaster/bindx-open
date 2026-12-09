package org.bindx.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformToolModelsTest {
    @Test
    fun parsePlatformToolsJson_parsesDescriptorsAndOptions() {
        val raw = """
            [
              {
                "toolName": "firecrawl_extract",
                "providerId": "firecrawl",
                "providerLabel": "Firecrawl",
                "source": "search_provider",
                "capability": "web_extract",
                "title": "Firecrawl Extract",
                "description": "Fetch a URL and return clean markdown via Firecrawl.",
                "leavesPhone": true,
                "parametersSchema": {
                  "type": "object",
                  "properties": { "url": { "type": "string" } },
                  "required": ["url"]
                },
                "options": [
                  {
                    "key": "format",
                    "label": "Output format",
                    "type": "enum",
                    "choices": ["markdown", "text"],
                    "default": "markdown"
                  },
                  {
                    "key": "maxResults",
                    "label": "Results per search",
                    "type": "int",
                    "min": 1,
                    "max": 20,
                    "default": "5"
                  }
                ]
              },
              {
                "toolName": "local_calc",
                "providerId": "calc",
                "providerLabel": "Local Calc",
                "source": "builtin",
                "capability": "math",
                "title": "Local Calc",
                "description": "Compute math locally.",
                "leavesPhone": false,
                "parametersSchema": "{\"type\":\"object\",\"properties\":{}}"
              }
            ]
        """.trimIndent()

        val tools = parsePlatformToolsJson(raw)
        assertEquals(2, tools.size)

        val fc = tools[0]
        assertEquals("firecrawl_extract", fc.toolName)
        assertEquals("firecrawl", fc.providerId)
        assertEquals("Firecrawl", fc.providerLabel)
        assertEquals("search_provider", fc.source)
        assertEquals("web_extract", fc.capability)
        assertEquals("Firecrawl Extract", fc.title)
        assertTrue(fc.leavesPhone)
        assertTrue(fc.parametersSchemaJson.contains("\"url\""))
        assertEquals(2, fc.options.size)
        assertEquals("format", fc.options[0].key)
        assertEquals(listOf("markdown", "text"), fc.options[0].choices)
        assertEquals("markdown", fc.options[0].defaultValue)
        assertNull(fc.options[0].min)
        assertNull(fc.options[0].max)
        assertEquals("maxResults", fc.options[1].key)
        assertEquals("int", fc.options[1].type)
        assertEquals(1, fc.options[1].min)
        assertEquals(20, fc.options[1].max)
        assertEquals("5", fc.options[1].defaultValue)

        val local = tools[1]
        assertEquals("local_calc", local.toolName)
        assertFalse(local.leavesPhone)
        assertTrue(local.options.isEmpty())
    }

    @Test
    fun parsePlatformToolsJson_handlesBlankOrMalformed() {
        assertTrue(parsePlatformToolsJson("").isEmpty())
        assertTrue(parsePlatformToolsJson("not json").isEmpty())
    }

    @Test
    fun parsePlatformToolResultJson_parsesOkAndError() {
        val ok = parsePlatformToolResultJson(
            """{"ok":true,"content":"hello world","provider":"brave","latencyMs":123}""",
        )
        assertTrue(ok.ok)
        assertEquals("hello world", ok.content)
        assertNull(ok.error)
        assertEquals("brave", ok.provider)
        assertEquals(123L, ok.latencyMs)

        val err = parsePlatformToolResultJson(
            """{"ok":false,"error":"HTTP 401","provider":"brave","latencyMs":42}""",
        )
        assertFalse(err.ok)
        assertEquals("HTTP 401", err.error)
        assertEquals("brave", err.provider)
        assertEquals(42L, err.latencyMs)
    }
}
