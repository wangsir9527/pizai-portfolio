package com.jev.probe.pet.jev

import com.jev.probe.jev.ReplyCandidateParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyCandidateParserTest {
    @Test fun extracts_json_and_keeps_exactly_three() {
        assertEquals(listOf("甲", "乙", "丙"), ReplyCandidateParser.parse("result:\n[\"甲\",\"乙\",\"丙\",\"丁\"]"))
    }

    @Test fun pads_short_or_invalid_output_with_safe_holding_line() {
        assertEquals(
            listOf("甲", "（稍等，我看下）", "（稍等，我看下）"),
            ReplyCandidateParser.parse("1. 甲")
        )
    }

    @Test fun bounds_each_candidate_before_it_can_reach_ranking() {
        val emoji = "\uD83D\uDE3C"
        val candidates = ReplyCandidateParser.parse(
            "[\"${emoji.repeat(161)}tail\",\"B\",\"C\"]"
        )

        assertEquals(160, candidates.first().codePointCount(0, candidates.first().length))
        assertTrue(Character.isLowSurrogate(candidates.first().last()))
        assertTrue(candidates.none { it.contains("tail") })
    }
}
