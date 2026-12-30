package dev.pocketagent

import com.anthropic.core.JsonValue
import com.anthropic.core.jsonMapper
import com.anthropic.models.beta.messages.BetaMessageParam
import com.anthropic.models.beta.messages.BetaToolUseBlock
import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryTest {
    @Test fun savedMessagesComeBackUnchangedAndToolInputIsReadable() {
        val json = """{"role":"assistant","content":[{"type":"thinking","thinking":"hm","signature":"c2ln"},""" +
            """{"type":"tool_use","id":"t1","name":"list_dir","input":{}},{"type":"tool_use","id":"t2","name":"glob","input":{"pattern":"*.md"}}]}"""
        val message = jsonMapper().readValue(json, BetaMessageParam::class.java)
        assertEquals(jsonMapper().readTree(json), jsonMapper().readTree(jsonMapper().writeValueAsString(message)))
        val inputs = message.blocks().mapNotNull { it.toolUse().orElse(null)?._input()?.toMap() }
        assertEquals(listOf(emptyMap(), mapOf("pattern" to "*.md")), inputs)
    }

    @Test fun emptyInputStraightFromAReply() {
        val use = BetaToolUseBlock.builder().id("t").name("list_dir").input(JsonValue.from(emptyMap<String, Any>())).build()
        assertEquals(emptyMap<String, Any?>(), use._input().toMap())
        assertEquals(emptyMap<String, Any?>(), use.toParam()._input().toMap())
    }
}
