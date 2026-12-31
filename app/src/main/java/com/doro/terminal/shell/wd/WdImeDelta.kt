package com.doro.terminal.shell.wd

/**
 * 软键盘文本增量的纯计算（照 SuperTurtleDev/anland v5 `SystemIME`）。
 *
 * 不引用 Android 类，JVM 单测直接覆盖：
 *   - [diff] 只对「本次组字」做前后缀 diff：返回要退的 code point 数 + 要发的新尾巴；
 *   - [commitDelta] commit 与当前组字完全相同 → 已发过，什么都不用发（上游快路径）；
 *     否则先退掉整段组字，再发提交文本。
 */
internal object WdImeDelta {

    fun diff(prev: String, next: String): Pair<Int, String> {
        var prefix = 0
        val min = minOf(prev.length, next.length)
        while (prefix < min && prev[prefix] == next[prefix]) prefix++
        // 不把代理对拆开
        if (prefix > 0 && Character.isHighSurrogate(prev[prefix - 1])) prefix--
        val erase = prev.codePointCount(prefix, prev.length)
        return erase to next.substring(prefix)
    }

    fun commitDelta(composing: String, commit: String): Pair<Int, String> {
        if (composing.isNotEmpty() && composing == commit) return 0 to ""
        return composing.codePointCount(0, composing.length) to commit
    }
}
