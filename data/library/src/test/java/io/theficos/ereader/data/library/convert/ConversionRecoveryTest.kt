package io.theficos.ereader.data.library.convert

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class ConversionRecoveryTest {
    @Test fun followsSharedRecoveryExamples() {
        val raw = checkNotNull(javaClass.classLoader?.getResourceAsStream("conversion-recovery.v1.json"))
            .bufferedReader().use { it.readText() }
        val examples = Json.parseToJsonElement(raw).jsonObject
        assertThat(examples.getValue("version").jsonPrimitive.int).isEqualTo(1)
        for (sequence in examples.getValue("sequences").jsonArray) {
            for (event in sequence.jsonObject.getValue("events").jsonArray) {
                val values = event.jsonArray
                assertThat(recoveryAction(values[0].jsonPrimitive.content, values[1].jsonPrimitive.boolean))
                    .isEqualTo(values[2].jsonPrimitive.content)
            }
        }
    }
}
