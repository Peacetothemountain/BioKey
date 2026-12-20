package com.android.BioKey.core.security

import com.android.BioKey.core.data.AppCategory
import com.android.BioKey.core.data.AppClassifier
import com.android.BioKey.core.data.PasswordManager
import com.android.BioKey.core.data.SecurityProfile

/**
 * Pure profile auto-sorting and built-in profile re-sorting logic extracted from [SecurityVault].
 */
internal object ProfileOrganizer {

    /** Which built-in profile (by id) each of [apps] that auto-sort may place goes in, given [profiles]. */
    fun autoSortPlacements(
        ownPackage: String,
        apps: List<Pair<String, AppCategory>>,
        profiles: List<SecurityProfile>,
        selected: Set<String>,
        excluded: Set<String>
    ): Map<String, Set<String>> {
        val profileIds = profiles.mapTo(HashSet()) { it.id }
        val offIds = profiles.filterNot { it.enabled }.mapTo(HashSet()) { it.id }
        val assigned = profiles.flatMapTo(HashSet()) { it.packages }
        val placements = HashMap<String, MutableSet<String>>()
        for ((pkg, category) in apps) {
            if (pkg == ownPackage) continue
            val aliases = PasswordManager.aliasesOf(pkg)
            if (aliases.any { it in assigned || it in excluded }) continue
            val target = AppClassifier.presetProfileFor(category)?.takeIf { it in profileIds } ?: continue
            // Locked by the owner on its own: filing it into a profile that's off would unlock it.
            if (target in offIds && aliases.any { it in selected }) continue
            placements.getOrPut(target) { HashSet() } += aliases
            assigned += aliases
        }
        return placements
    }

    /** Computes a non-destructive preview of how [apps] should be re-organized across built-in profiles. */
    fun planProfileResort(
        ownPackage: String,
        apps: List<Pair<String, AppCategory>>,
        profiles: List<SecurityProfile>,
        selected: Set<String>,
        excluded: Set<String>,
        autoSortOn: Boolean
    ): SecurityVault.ProfileResortPlan {
        val presetIds = profiles.filter { it.id in SecurityProfile.PRESET_IDS }.mapTo(HashSet()) { it.id }
        val offIds = profiles.filterNot { it.enabled }.mapTo(HashSet()) { it.id }
        val seen = HashSet<String>()
        val moves = ArrayList<Pair<String, String>>()
        val removals = LinkedHashSet<String>()
        val additions = ArrayList<Pair<String, String>>()
        for ((pkg, category) in apps) {
            if (pkg == ownPackage) continue
            val aliases = PasswordManager.aliasesOf(pkg)
            if (aliases.any { !seen.add(it) }) continue
            val current = profiles.firstOrNull { p -> aliases.any { it in p.packages } }
            val desired = AppClassifier.presetProfileFor(category)?.takeIf { it in presetIds }
            if (current != null) {
                // Leave user-created custom profiles completely untouched.
                if (current.id !in SecurityProfile.PRESET_IDS) continue
                if (desired == current.id) continue
                if (desired != null) {
                    moves += pkg to desired
                } else {
                    removals += pkg
                }
            } else if (autoSortOn && desired != null && aliases.none { it in excluded }) {
                if (desired in offIds && aliases.any { it in selected }) continue
                additions += pkg to desired
            }
        }
        return SecurityVault.ProfileResortPlan(moves, removals, additions)
    }
}
