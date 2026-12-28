package app.tidy.android.organize

import app.tidy.android.domain.Category
import app.tidy.android.domain.buildFolders

/**
 * The preview's hand edits on Tidy's proposal: [moves] puts apps in another
 * proposed folder (null = outside any folder), [renames] renames proposed
 * folders. Both maps are keyed by Tidy's proposed folder names, while the
 * screen passes the currently shown (possibly already renamed) folder names.
 */
data class Edits(
    val moves: Map<String, String?> = emptyMap(),
    val renames: Map<String, String> = emptyMap(),
) {
    /** Proposed folder name behind a name currently shown in the preview. */
    fun proposedName(shown: String): String =
        renames.entries.firstOrNull { it.value == shown }?.key ?: shown

    fun moveApp(app: String, shownFolder: String?): Edits =
        copy(moves = moves + (app to shownFolder?.let(::proposedName)))

    /**
     * Renames the folder currently shown as [from] to [to] (trimmed).
     * Ignores blank names or names already used by another folder in
     * [takenNames] (all currently shown target folder names). Reverting to
     * the proposed name clears the rename entry.
     */
    fun renameFolder(from: String, to: String, takenNames: Set<String>): Edits {
        val trimmed = to.trim()
        if (trimmed.isEmpty() || trimmed == from) return this
        if (trimmed in takenNames) return this
        val key = proposedName(from)
        // Drop any stale rename from a folder that dissolved and previously held this name.
        val cleaned = renames.filterValues { it != trimmed }
        val updated = if (trimmed == key) cleaned - key else cleaned + (key to trimmed)
        return copy(renames = updated)
    }
}

/**
 * Turns "what the apps screen should look like" into steps, and builds that
 * target for each way of organizing. Pure, so all of it is unit-tested; the
 * screen work is [Executor]'s.
 */
object Planner {

    /**
     * Keep the user's folders as they are; only file the apps that are outside
     * any folder: into the user's folder for their category ([Taxonomy]), or
     * into a new folder when at least [minNewFolder] of them share a category
     * nobody's folder covers. Anything else stays where it is.
     */
    fun keepFolders(
        current: DrawerLayout,
        categoryOf: (String) -> Category?,
        nameOf: (Category) -> String,
        minNewFolder: Int = 2,
    ): DrawerLayout {
        val taxonomy = Taxonomy.learn(current, categoryOf)
        val additions = mutableMapOf<String, MutableList<String>>()
        val unfiled = mutableListOf<String>()
        for (app in current.loose) {
            val folder = categoryOf(app)?.let(taxonomy::get)
            if (folder != null) additions.getOrPut(folder) { mutableListOf() } += app else unfiled += app
        }
        val newFolders = unfiled
            .groupBy(categoryOf)
            .filterKeys { it != null && it != Category.ETC }
            .filterValues { it.size >= minNewFolder }
            .map { (category, apps) -> DrawerFolder(nameOf(category!!), apps) }
            .filter { new -> current.folder(new.name) == null }
        val filed = newFolders.flatMap { it.apps }.toSet()
        return DrawerLayout(
            folders = current.folders.map { it.copy(apps = it.apps + additions[it.name].orEmpty()) } + newFolders,
            loose = unfiled.filter { it !in filed },
        )
    }

    /**
     * Ignore the user's folders and sort everything from scratch: one folder per
     * category with at least two apps (biggest first, System and Other last);
     * an app alone in its category stays outside.
     */
    fun rebuild(
        current: DrawerLayout,
        categoryOf: (String) -> Category?,
        nameOf: (Category) -> String,
    ): DrawerLayout {
        val apps = current.allApps
        val (categorized, unknown) = apps.partition { categoryOf(it) != null }
        val folders = buildFolders(categorized, { categoryOf(it)!! }, { it })
        val (real, single) = folders.partition { it.apps.size >= 2 }
        return DrawerLayout(
            folders = real.map { DrawerFolder(nameOf(it.category), it.apps) },
            loose = single.flatMap { it.apps } + unknown,
        )
    }

    /**
     * The preview's edits on a proposed [target]: [moves] puts apps in another
     * target folder (null = outside any folder), [renames] renames target
     * folders. A folder left with one app or fewer dissolves into loose apps,
     * unless it's the user's own folder in [current] and still holds all the
     * apps it has there (what's read as one app can be more: labels repeat, as
     * with Dual Messenger copies).
     * Moves for apps not in [target] are ignored, and a rename that is blank or
     * would collide with another kept folder's name is ignored so the resulting
     * layout never has duplicate folder names.
     */
    fun edit(
        current: DrawerLayout,
        target: DrawerLayout,
        moves: Map<String, String?>,
        renames: Map<String, String>,
    ): DrawerLayout {
        val present = target.allApps.toSet()
        val validMoves = moves.filterKeys { it in present }
        val folders = target.folders.map { f -> f.copy(apps = f.apps.filter { it !in validMoves }) }.toMutableList()
        val loose = target.loose.filter { it !in validMoves }.toMutableList()
        for ((app, folder) in validMoves) {
            val i = folders.indexOfFirst { it.name == folder }
            if (i >= 0) folders[i] = folders[i].copy(apps = folders[i].apps + app) else loose += app
        }
        val (kept, tooSmall) = folders.partition { f ->
            f.apps.size >= 2 || current.folder(f.name)?.let { f.apps.containsAll(it.apps) } == true
        }
        val resolvedNames = resolveRenames(kept.map { it.name }, renames)
        return DrawerLayout(
            folders = kept.zip(resolvedNames) { f, name -> f.copy(name = name) },
            loose = loose + tooSmall.flatMap { it.apps },
        )
    }

    /**
     * Applies trimmed non-blank [renames] to [names] without creating duplicate
     * folder names. An unrenamed folder keeps its name over a colliding rename;
     * among colliding renames, the first wins and the rest keep their original
     * names. Valid swaps and chains are preserved.
     */
    private fun resolveRenames(names: List<String>, renames: Map<String, String>): List<String> {
        val result = names.map { name -> renames[name]?.trim()?.takeIf(String::isNotEmpty) ?: name }.toMutableList()
        while (true) {
            val counts = result.groupingBy { it }.eachCount()
            val duplicate = result.indices
                .firstOrNull { counts.getValue(result[it]) > 1 && result[it] != names[it] }
                ?.let(result::get)
                ?: return result
            val indices = result.indices.filter { result[it] == duplicate }
            val keeper = indices.firstOrNull { result[it] == names[it] } ?: indices.first()
            for (i in indices) {
                if (i != keeper && result[i] != names[i]) result[i] = names[i]
            }
        }
    }

    /**
     * A "keep my folders" [target] previewed on [before], carried over to [now],
     * the screen as it is when applying. Only the app moves the preview showed
     * are made, and only where they still make sense: the app is where it was,
     * and its folder is still there (or still to be made). Whatever the user
     * changed meanwhile stays, and a folder the preview didn't dissolve isn't
     * dissolved now either.
     */
    fun rebase(before: DrawerLayout, target: DrawerLayout, now: DrawerLayout): DrawerLayout {
        if (now == before) return target
        fun DrawerLayout.place(app: String) = folders.firstOrNull { app in it.apps }?.name
        val made = target.folders.map { it.name }.filter { before.folder(it) == null && now.folder(it) == null }
        val proposed = now.copy(folders = now.folders + made.map { DrawerFolder(it, emptyList()) })
        var moves = target.allApps.distinct()
            .filter { before.place(it) != target.place(it) && before.place(it) == now.place(it) }
            .associateWith { target.place(it) }
            .filterValues { it == null || it in made || (before.folder(it) != null && now.folder(it) != null) }
        while (true) {
            val result = edit(now, proposed, moves, emptyMap())
            val lost = now.folders.map { it.name }.filter { name ->
                result.folder(name) == null && (before.folder(name) == null || target.folder(name) != null)
            }
            val fewer = moves.filterKeys { now.place(it) !in lost }
            if (fewer.size == moves.size) return result
            moves = fewer
        }
    }

    /**
     * Steps from [current] to [target], touching as little as possible. A
     * current folder survives when the target has a folder of the same name
     * that still holds all its apps (missing ones are moved in); any other
     * folder is dissolved and, if the target wants it, made again. Target
     * apps not on the phone are skipped, and a target folder left with one
     * app isn't made (One UI folders need two); if it's there already, it
     * stays, extra apps and all ([foldersToLeave]). A folder with exactly the right apps under
     * another name is renamed instead. Order: rename, dissolve, add, create.
     */
    fun steps(current: DrawerLayout, target: DrawerLayout): List<Step> {
        val onPhone = current.allApps.toSet()
        val goals = target.folders.map { it.copy(apps = it.apps.filter(onPhone::contains)) }
        val wanted = withLeftFolders(current, goals, foldersToLeave(current, goals))

        val kept = current.folders.filter { folder ->
            val goal = wanted.firstOrNull { it.name == folder.name }
            goal != null && goal.apps.containsAll(folder.apps)
        }.map { it.name }.toSet()

        // A folder holding exactly a wanted folder's apps under another name only needs renaming.
        val renames = mutableListOf<Step.RenameFolder>()
        val renamedTo = mutableSetOf<String>()
        for (folder in current.folders.filter { it.name !in kept }) {
            val goal = wanted.firstOrNull { w ->
                w.name !in kept && w.name !in renamedTo && current.folder(w.name) == null &&
                    w.apps.isNotEmpty() && w.apps.toSet() == folder.apps.toSet()
            } ?: continue
            renames += Step.RenameFolder(folder.name, goal.name)
            renamedTo += goal.name
        }
        val renamedFrom = renames.map { it.from }.toSet()

        val dissolve = current.folders.filter { it.name !in kept && it.name !in renamedFrom }.map { Step.Dissolve(it.name) }
        val moves = wanted.filter { it.name in kept }.mapNotNull { goal ->
            val already = current.folder(goal.name)!!.apps.toSet()
            goal.apps.filter { it !in already }.takeIf { it.isNotEmpty() }?.let { Step.AddToFolder(it, goal.name) }
        }
        val creates = wanted.filter { it.name !in kept && it.name !in renamedTo && it.apps.size >= 2 }
            .map { Step.CreateFolder(it.name, it.apps) }
        return renames + dissolve + moves + creates
    }

    /**
     * Current folders the target wants with a single app but that hold others
     * too (undoing a run that added to a one-app folder). Tidy can neither take
     * an app out of a folder nor make a one-app folder, so dissolving one loses
     * it for good; leaving the extra apps in it is the smaller harm. Not when
     * those apps are what another wanted folder needs to exist at all.
     */
    private fun foldersToLeave(current: DrawerLayout, goals: List<DrawerFolder>): Set<String> {
        val left = mutableSetOf<String>()
        for (goal in goals.filter { it.apps.size == 1 }) {
            val folder = current.folder(goal.name) ?: continue
            if (goal.apps.containsAll(folder.apps)) continue
            val wanted = withLeftFolders(current, goals, left + goal.name)
            val costsAnother = goals.zip(wanted).any { (before, after) ->
                before.apps.size >= 2 && after.apps.size < 2 &&
                    current.folder(after.name)?.let { after.apps.containsAll(it.apps) } != true
            }
            if (!costsAnother) left += goal.name
        }
        return left
    }

    /** [goals] when the folders in [left] keep every app they hold now: no other folder can have those. */
    private fun withLeftFolders(current: DrawerLayout, goals: List<DrawerFolder>, left: Set<String>): List<DrawerFolder> {
        val holder = current.folders.filter { it.name in left }.flatMap { f -> f.apps.map { it to f.name } }.toMap()
        return goals.map { goal ->
            val free = goal.apps.filter { app -> holder[app].let { it == null || it == goal.name } }
            goal.copy(apps = if (goal.name in left) (current.folder(goal.name)!!.apps + free).distinct() else free)
        }
    }
}
