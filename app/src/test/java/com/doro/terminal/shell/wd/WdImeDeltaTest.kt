package com.doro.terminal.shell.wd

import org.junit.Assert.assertEquals
import org.junit.Test

class WdImeDeltaTest {
    @Test
    fun composingAppendOnlySendsNewTail() {
        assertEquals(0 to "", WdImeDelta.diff("", ""))
        assertEquals(0 to "n", WdImeDelta.diff("", "n"))
        assertEquals(0 to "i", WdImeDelta.diff("n", "ni"))
        assertEquals(0 to "hao", WdImeDelta.diff("ni", "nihao"))
    }

    @Test
    fun composingRewriteBackspacesChangedTailOnly() {
        // 拼音改字：ni → nu 退掉 i 发 u
        assertEquals(1 to "u", WdImeDelta.diff("ni", "nu"))
        // 候选撤销：整段拼音退掉
        assertEquals(3 to "", WdImeDelta.diff("nih", ""))
    }

    @Test
    fun composingSeededFromRegionDoesNotDuplicate() {
        // 上游 setComposingRegion 的场景：已上屏 "shado"，退格后 IME 把 "shad"
        // 重新标成组字区再 setComposingText("shad")。组字跟踪必须先用 "shad"
        // 重新 seed，diff 才会是「什么都不用发」，而不是再把 "shad" 追加一遍
        // （那正是 "shado"+"shad" → "shadoshad" 的重复 bug）。
        assertEquals(0 to "", WdImeDelta.diff("shad", "shad"))
        // 重新组字后替换成 "shadow"：前缀 "shad" 相同，只发 "ow"
        assertEquals(0 to "ow", WdImeDelta.diff("shad", "shadow"))
        // 组字改短：退掉尾巴
        assertEquals(2 to "", WdImeDelta.diff("shad", "sh"))
    }

    @Test
    fun commitEqualToComposingIsNotResent() {
        assertEquals(0 to "", WdImeDelta.commitDelta("你", "你"))
        assertEquals(0 to "", WdImeDelta.commitDelta("nihao", "nihao"))
    }

    @Test
    fun commitReplacesComposingWithBackspacesAndText() {
        // 拼音 "nihao" → 候选 "你好"：退 5 个 code point，发 "你好"
        assertEquals(5 to "你好", WdImeDelta.commitDelta("nihao", "你好"))
        // 没有组字时直接发文本
        assertEquals(0 to "你好", WdImeDelta.commitDelta("", "你好"))
    }

    @Test
    fun surrogatePairsCountAsOneCodePoint() {
        // 组字是 emoji（2 个 UTF-16 单元、1 个 code point）→ 退格数按 code point 算
        assertEquals(1 to "", WdImeDelta.diff("😀", ""))
        assertEquals(1 to "a", WdImeDelta.diff("😀", "a"))
    }
}
