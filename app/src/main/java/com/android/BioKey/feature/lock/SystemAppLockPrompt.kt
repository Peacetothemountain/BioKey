package com.android.BioKey.feature.lock

import android.annotation.SuppressLint
import android.content.res.Resources
import com.android.BioKey.core.data.AppText

/**
 * The words of Android's own App lock prompt ([SystemAppLock]), as Android has them in the phone's
 * language: "This app is protected with app lock" ([oneApp]), beside the app's name and icon, or,
 * with several locked apps on screen at once, "X and Y are protected with app lock" ([twoApps],
 * [threeApps], [fourOrMoreApps]). Read from Android's own resources ([fromSystem]), so they match
 * the prompt in any language; a prompt with none of them isn't Android's App lock prompt.
 */
internal class SystemAppLockPrompt(
    oneApp: String,
    twoApps: String? = null,
    threeApps: String? = null,
    /** The prompt's own title ("Verify it's you"): what Android calls its window too. */
    title: String? = null,
    /** ICU plural format naming the first three apps when 4+ locked apps are on screen at once. */
    fourOrMoreApps: String? = null
) {

    private val oneApp = AppText.cleanLabel(oneApp, 256)
    private val title = title?.let { AppText.cleanLabel(it, 256) }

    companion object {
        /** What SystemUI names the prompt's window itself, whatever its title. */
        private const val PROMPT_WINDOW = "BiometricPrompt"

        /**
         * Android's own words, or null where it has none (before Android 17 QPR3, or another
         * build). Looked up by name: they aren't BioKey's strings, so there's no R field to use.
         */
        @SuppressLint("DiscouragedApi")
        fun fromSystem(): SystemAppLockPrompt? = runCatching {
            val res = Resources.getSystem()
            fun words(name: String): String? = res.getIdentifier(name, "string", SystemAppLock.PACKAGE).takeIf { it != 0 }?.let(res::getString)
            val one = words("locked_app_biometric_prompt_desc_one_app") ?: return null
            SystemAppLockPrompt(
                one,
                words("locked_app_biometric_prompt_desc_two_apps"),
                words("locked_app_biometric_prompt_desc_three_apps"),
                words("biometric_dialog_default_title"),
                words("locked_app_biometric_prompt_desc_four_or_more_apps")
            )
        }.getOrNull()

        /**
         * A pattern matching [format] ("%1$s and %2$s are protected with app lock") with any names
         * in its places, each name in the group its number says (languages reorder them). Null for
         * a format with no places.
         */
        internal fun patternOf(format: String): Pair<Regex, List<Int>>? {
            val cleaned = AppText.cleanLabel(format, 256)
            val place = Regex("%(\\d+)\\\$s")
            val order = place.findAll(cleaned).map { it.groupValues[1].toInt() }.toList()
            if (order.isEmpty()) return null
            val parts = cleaned.split(place).map { Regex.escape(it) }
            return Regex(parts.joinToString("(.+?)")) to order
        }

        /**
         * Patterns for Android's ICU plural 4+ apps string (`{count, plural, =1 {{app1}, {app2},
         * {app3}, and # other app ...} other {...}}`), capturing only the explicitly named apps
         * in their numbered order. Unnamed extra apps behind `#` are never attributed.
         */
        internal fun pluralPatternsOf(format: String): List<Pair<Regex, List<Int>>> {
            val trimmed = format.trim()
            if (!trimmed.startsWith('{') || !trimmed.endsWith('}')) return emptyList()
            // Skip `{count, plural,` to the branch list.
            var commas = 0
            var depth = 0
            var pos = 0
            while (pos < trimmed.length) {
                when (trimmed[pos]) {
                    '{' -> depth++
                    '}' -> depth--
                    ',' -> if (depth == 1 && ++commas == 2) {
                        pos++
                        break
                    }
                }
                pos++
            }
            if (commas < 2) return emptyList()
            val token = Regex("\\{app(\\d+)\\}|#|\\{count\\}")
            val seen = HashSet<Pair<String, List<Int>>>()
            val result = ArrayList<Pair<Regex, List<Int>>>()
            while (pos < trimmed.length) {
                while (pos < trimmed.length && trimmed[pos] != '{' && trimmed[pos] != '}') pos++
                if (pos >= trimmed.length || trimmed[pos] == '}') break
                val start = pos + 1
                var branchDepth = 1
                pos++
                while (pos < trimmed.length && branchDepth > 0) {
                    when (trimmed[pos]) {
                        '{' -> branchDepth++
                        '}' -> branchDepth--
                    }
                    pos++
                }
                if (branchDepth != 0) break
                val body = AppText.cleanLabel(trimmed.substring(start, pos - 1).replace("''", "'"), 256)
                val order = ArrayList<Int>()
                val sb = StringBuilder()
                var last = 0
                for (m in token.findAll(body)) {
                    sb.append(Regex.escape(body.substring(last, m.range.first)))
                    val appIndex = m.groupValues[1]
                    if (appIndex.isNotEmpty()) {
                        sb.append("(.+?)")
                        order += appIndex.toInt()
                    } else {
                        sb.append("\\p{Nd}+")
                    }
                    last = m.range.last + 1
                }
                if (order.isEmpty()) continue
                sb.append(Regex.escape(body.substring(last)))
                val pattern = sb.toString()
                if (seen.add(pattern to order)) result += Regex(pattern) to order
            }
            return result
        }
    }

    // Most-specific forms first: "A, B, C, and 1 other app..." and "A, B, and C..." would
    // otherwise be matched loosely by the shorter "A and B..." pattern.
    private val forms = fourOrMoreApps?.let(::pluralPatternsOf).orEmpty() +
        listOfNotNull(threeApps, twoApps).mapNotNull(::patternOf)

    /**
     * Whether a window titled [windowTitle] is a biometric prompt's (SystemUI's own name for it,
     * or the title Android's App lock gives its prompt): never the notification shade or a
     * heads-up, which can show any words at all.
     */
    fun isPromptWindow(windowTitle: CharSequence?): Boolean {
        val t = AppText.cleanLabel(windowTitle, 256).takeIf { it.isNotEmpty() } ?: return false
        return t == PROMPT_WINDOW || (title != null && t == title)
    }

    /**
     * The names on a prompt whose texts are [texts], or null if it isn't Android's App lock prompt.
     * One app: every other text there but its title, its name among them (beside the buttons, which
     * name no app); several: the names in its sentence, in their order.
     */
    fun namesIn(texts: List<String>): List<String>? {
        val cleaned = texts.map { AppText.cleanLabel(it, 256) }.filter { it.isNotEmpty() }
        if (oneApp in cleaned) return cleaned.filter { it != oneApp && it != title }
        for (text in cleaned) {
            for ((pattern, order) in forms) {
                val match = pattern.matchEntire(text) ?: continue
                val names = match.groupValues.drop(1).map { AppText.cleanLabel(it, 256) }
                return order.indices.sortedBy { order[it] }.map { names[it] }
            }
        }
        return null
    }

    /** Whether [texts] come from a prompt naming one app ([oneApp]): then exactly one name must match. */
    fun namesOneApp(texts: List<String>): Boolean = texts.any { AppText.cleanLabel(it, 256) == oneApp }
}
