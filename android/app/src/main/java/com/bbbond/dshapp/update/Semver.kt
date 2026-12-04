package com.bbbond.dshapp.update

/**
 * 语义化版本（semver 2.0 的比较子集）：只负责发布 tag 与本机 versionName 的先后判断。
 *
 * 接受 `v0.6.14`、`0.6.14`、`1.2`、`1` 这类常见写法；预发布标识（如 `-beta.2`）按 semver
 * 规则比较（数值标识按数值、文本按字典序，正式版高于同号预发布版），构建元数据（`+...`）
 * 不参与比较。解析失败返回 null，由调用方转成可读的检查失败原因。
 */
data class Semver(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val prerelease: List<String> = emptyList(),
) : Comparable<Semver> {

    fun display(): String = buildString {
        append(major).append('.').append(minor).append('.').append(patch)
        if (prerelease.isNotEmpty()) append('-').append(prerelease.joinToString("."))
    }

    override fun compareTo(other: Semver): Int {
        val core = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })
        if (core != 0) return core
        // 没有预发布标识的正式版更高。
        if (prerelease.isEmpty() && other.prerelease.isEmpty()) return 0
        if (prerelease.isEmpty()) return 1
        if (other.prerelease.isEmpty()) return -1
        val common = minOf(prerelease.size, other.prerelease.size)
        for (index in 0 until common) {
            val left = prerelease[index]
            val right = other.prerelease[index]
            val leftNumber = left.toIntOrNull()
            val rightNumber = right.toIntOrNull()
            val compared = when {
                leftNumber != null && rightNumber != null -> leftNumber.compareTo(rightNumber)
                leftNumber != null -> -1 // 数值标识优先级低于文本标识
                rightNumber != null -> 1
                else -> left.compareTo(right)
            }
            if (compared != 0) return compared
        }
        return prerelease.size.compareTo(other.prerelease.size)
    }

    companion object {
        private val numeric = Regex("[0-9]+")
        private val prereleaseIdentifier = Regex("[0-9A-Za-z-]+")

        fun parse(raw: String?): Semver? {
            val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val withoutPrefix = text.removePrefix("v").removePrefix("V")
            val withoutBuild = withoutPrefix.substringBefore('+')
            val dash = withoutBuild.indexOf('-')
            val core = if (dash >= 0) withoutBuild.substring(0, dash) else withoutBuild
            val prereleaseText = if (dash >= 0) withoutBuild.substring(dash + 1) else ""

            val parts = core.split('.')
            if (parts.size !in 1..3) return null
            val numbers = parts.map { part ->
                if (!numeric.matches(part)) return null
                part.toIntOrNull()?.takeIf { it >= 0 } ?: return null
            }
            val prerelease = if (dash >= 0) {
                if (prereleaseText.isEmpty()) return null
                val identifiers = prereleaseText.split('.')
                if (identifiers.any { it.isEmpty() || !prereleaseIdentifier.matches(it) }) return null
                identifiers
            } else {
                emptyList()
            }
            return Semver(
                major = numbers[0],
                minor = numbers.getOrElse(1) { 0 },
                patch = numbers.getOrElse(2) { 0 },
                prerelease = prerelease,
            )
        }
    }
}
