package com.jev.probe.pet.memory.db

import com.jev.probe.json.*
import org.junit.Assert.*
import org.junit.Test

class StrictJsonReaderTest {
    @Test fun `解析器理解转义字符串和括号而不是用正则扫描`() {
        val json = "{\"text\":\"escaped \\\" quote } ] [ { and \\\\ slash\",\"n\":1e3}"
        val objectValue = StrictJsonReader.parseObject(json, json.length)

        assertEquals("escaped \" quote } ] [ { and \\ slash", objectValue.string("text"))
        assertEquals(1000L, objectValue.long("n"))
    }

    @Test fun `解析器在任意对象层级拒绝解码后相同的重复key`() {
        listOf(
            "{\"a\":1,\"a\":2}",
            "{\"outer\":{\"a\\\"}]\":1,\"a\\u0022}]\":2}}"
        ).forEach { json ->
            try {
                StrictJsonReader.parseObject(json, json.length)
                fail("duplicate key must fail")
            } catch (expected: StrictJsonException) {
                assertEquals(StrictJsonFailure.DUPLICATE_KEY, expected.reason)
            }
        }
    }

    @Test fun `精确整数解析覆盖Int和Long边界及科学计数法`() {
        val json = """
            {"intMin":-2147483648,"intMax":2147483647,
             "longMin":-9223372036854775808,"longMax":9223372036854775807,"scientific":1e3}
        """.trimIndent()
        val value = StrictJsonReader.parseObject(json, json.length)

        assertEquals(Int.MIN_VALUE, value.int("intMin"))
        assertEquals(Int.MAX_VALUE, value.int("intMax"))
        assertEquals(Long.MIN_VALUE, value.long("longMin"))
        assertEquals(Long.MAX_VALUE, value.long("longMax"))
        assertEquals(1000L, value.long("scientific"))
    }

    @Test fun `字节入口拒绝非法UTF8而不是替换字符`() {
        val invalid = byteArrayOf('{'.code.toByte(), '"'.code.toByte(), 'x'.code.toByte(),
            '"'.code.toByte(), ':'.code.toByte(), '"'.code.toByte(), 0xc3.toByte(), 0x28,
            '"'.code.toByte(), '}'.code.toByte())
        try {
            StrictJsonReader.parseObject(invalid, invalid.size)
            fail("invalid UTF-8 must fail")
        } catch (expected: StrictJsonException) {
            assertEquals(StrictJsonFailure.INVALID_UTF8, expected.reason)
        }
    }

    @Test fun `字节入口可严格解析任意JSON根值`() {
        val bytes = "[1,{\"name\":\"皮崽\"}]".toByteArray(Charsets.UTF_8)
        val value = StrictJsonReader.parse(bytes, bytes.size)
            as StrictJsonArray

        assertEquals(1, (value.values[0] as StrictJsonNumber).intExact())
        assertEquals("皮崽", (value.values[1] as StrictJsonObject).string("name"))
    }

    @Test fun `JSON数字词法全程只接受ASCII数字`() {
        val json = "1\u0662"
        try {
            StrictJsonReader.parse(json, json.length)
            fail("non-ASCII digit must fail")
        } catch (expected: StrictJsonException) {
            assertEquals(StrictJsonFailure.SYNTAX, expected.reason)
        }
    }

    @Test fun `输入上限由调用方按数据域明确决定`() {
        val json = "{\"text\":\"12345678901234567890\"}"
        try {
            StrictJsonReader.parseObject(json, 16)
            fail("caller limit must be enforced")
        } catch (expected: StrictJsonException) {
            assertEquals(StrictJsonFailure.RANGE, expected.reason)
        }
        assertEquals("12345678901234567890",
            StrictJsonReader.parseObject(json, json.length).string("text"))
    }

    @Test fun `RFC非法数字和尾随token全部拒绝`() {
        val invalid = listOf(
            "00", "01", "-01", "+1", ".1", "1.", "1e", "1e+", "--1", "NaN", "Infinity",
            "{}{}", "[] garbage", "truefalse", "[1,]", "{\"a\":1,}", "\"\\x\"", "\"raw\u0001control\""
        )
        invalid.forEach(::assertSyntaxFailure)
    }

    @Test fun `RFC合法数字全部接受`() {
        listOf("-0", "1.0", "1e3", "1E+3", "1e-3").forEach { token ->
            assertTrue(StrictJsonReader.parse(token, token.length) is StrictJsonNumber)
        }
    }

    @Test fun `嵌套深度64合法而65拒绝`() {
        val boundary = "[".repeat(64) + "]".repeat(64)
        assertTrue(StrictJsonReader.parse(boundary, boundary.length) is StrictJsonArray)

        val oversized = "[".repeat(65) + "]".repeat(65)
        assertRangeFailure(oversized)
    }

    @Test fun `容器项数默认一万且completion可显式放宽到两万零二`() {
        val boundary = jsonArrayOfNulls(10_000)
        assertEquals(10_000,
            (StrictJsonReader.parse(boundary, boundary.length) as StrictJsonArray).values.size)

        val oversized = jsonArrayOfNulls(10_001)
        assertRangeFailure(oversized)

        val completionBoundary = jsonArrayOfNulls(20_002)
        assertEquals(20_002, (StrictJsonReader.parse(
            completionBoundary,
            completionBoundary.length,
            maxItems = 20_002
        ) as StrictJsonArray).values.size)

        val completionOverflow = jsonArrayOfNulls(20_003)
        try {
            StrictJsonReader.parse(
                completionOverflow,
                completionOverflow.length,
                maxItems = 20_002
            )
            fail("completion item limit + 1 must fail")
        } catch (expected: StrictJsonException) {
            assertEquals(StrictJsonFailure.RANGE, expected.reason)
        }
    }

    private fun assertSyntaxFailure(json: String) {
        try {
            StrictJsonReader.parse(json, json.length)
            fail("invalid JSON must fail: $json")
        } catch (expected: StrictJsonException) {
            assertEquals("unexpected failure for $json", StrictJsonFailure.SYNTAX, expected.reason)
        }
    }

    private fun assertRangeFailure(json: String) {
        try {
            StrictJsonReader.parse(json, json.length)
            fail("limit overflow must fail")
        } catch (expected: StrictJsonException) {
            assertEquals(StrictJsonFailure.RANGE, expected.reason)
        }
    }

    private fun jsonArrayOfNulls(count: Int): String = buildString(count * 5 + 2) {
        append('[')
        repeat(count) { index ->
            if (index > 0) append(',')
            append("null")
        }
        append(']')
    }
}
