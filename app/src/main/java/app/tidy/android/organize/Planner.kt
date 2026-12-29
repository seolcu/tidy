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
     * dissolved now either. Nor is one it did dissolve, if the user has put more
     * in it since or the new folder its app was meant for can't be made any more.
     * An app that shares its name with another one (Dual Messenger) stays put:
     * there's no telling which of the two was meant.
     */
    fun rebase(before: DrawerLayout, target: DrawerLayout, now: DrawerLayout): DrawerLayout {
        if (now == before) return target
        fun DrawerLayout.place(app: String) = folders.firstOrNull { app in it.apps }?.name
        val made = target.folders.map { it.name }.filter { before.folder(it) == null && now.folder(it) == null }
        val proposed = now.copy(folders = now.folders + made.map { DrawerFolder(it, emptyList()) })
        fun DrawerLayout.repeated() = allApps.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        val ambiguous = before.repeated() + now.repeated()
        var moves = target.allApps.distinct()
            .filter { it !in ambiguous && before.place(it) != target.place(it) && before.place(it) == now.place(it) }
            .associateWith { target.place(it) }
            .filterValues { it == null || it in made || (before.folder(it) != null && now.folder(it) != null) }
        while (true) {
            val result = edit(now, proposed, moves, emptyMap())
            val lost = now.folders.map { it.name }.filter { name ->
                val shown = before.folder(name)
                result.folder(name) == null &&
                    (shown == null || target.folder(name) != null || !shown.apps.containsAll(now.folder(name)!!.apps))
            }
            val fewer = moves.filter { (app, to) -> now.place(app) !in lost && (to !in made || result.folder(to!!) != null) }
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
     * app isn't made (One UI folders need two -- of different names, as a step
     * moves one icon per name). A folder with exactly the right apps under
     * another name is renamed instead, except to one of [notRenamed]. Order:
     * rename, dissolve, add, create.
     */
    fun steps(current: DrawerLayout, target: DrawerLayout, notRenamed: Set<String> = emptySet()): List<Step> {
        val onPhone = current.allApps.toSet()
        val wanted = target.folders.map { it.copy(apps = it.apps.filter(onPhone::contains)) }

        val kept = current.folders.filter { folder ->
            val goal = wanted.firstOrNull { it.name == folder.name }
            goal != null && goal.apps.containsAll(folder.apps)
        }.map { it.name }.toSet()

        // A folder holding exactly a wanted folder's apps under another name only needs renaming.
        val renames = mutableListOf<Step.RenameFolder>()
        val renamedTo = mutableSetOf<String>()
        for (folder in current.folders.filter { it.name !in kept }) {
            val goal = wanted.firstOrNull { w ->
                w.name !in kept && w.name !in renamedTo && w.name !in notRenamed && current.folder(w.name) == null &&
                    w.apps.size >= 2 && w.apps.toSet() == folder.apps.toSet()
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
        val creates = wanted.filter { it.name !in kept && it.name !in renamedTo && it.apps.distinct().size >= 2 }
            .map { Step.CreateFolder(it.name, it.apps) }
        return renames + dissolve + moves + creates
    }

    /**
     * What the preview shows for [target]: the folders [steps] will leave, in
     * [target]'s order, with every other app on the screen outside. It differs from
     * [target] only where names repeat (Dual Messenger): a folder gets one icon
     * per name, and one that would hold a single name isn't made.
     */
    fun shown(current: DrawerLayout, target: DrawerLayout): DrawerLayout {
        val after = current.after(steps(current, target))
        val folders = target.folders.mapNotNull { goal ->
            val real = after.folder(goal.name) ?: return@mapNotNull null
            goal.copy(apps = goal.apps.distinct().filter { it in real.apps })
        }
        val outside = current.allApps.toMutableList()
        folders.forEach { folder -> folder.apps.forEach(outside::remove) }
        val asInTarget = target.loose.filter(outside::remove)
        return DrawerLayout(folders, asInTarget + outside)
    }

    /**
     * Steps that put [snapshot] back: [steps], except that a folder it wants
     * with a single app isn't dissolved for holding others too (the run added
     * them), or for having been renamed since. Tidy can neither take an app out
     * of a folder nor make a one-app folder, so dissolving one loses it for
     * good; the extra apps stay in it instead. Only when every app [steps]
     * would put into a folder still gets there: apps that came from another
     * folder go back to it first.
     *
     * With several apps of the same name (Dual Messenger), folders can want more
     * of them than the screen shows outside: one may be gone or in a folder that
     * stays, or be there after all, as two in one place are read as one. Nothing
     * tells which, so those folders are first put back without the app, and
     * adding it is tried last ([Plan.unsure]).
     */
    fun undoPlan(current: DrawerLayout, snapshot: DrawerLayout): Plan {
        val onPhone = current.allApps.toSet()
        val wanted = snapshot.copy(folders = snapshot.folders.map { it.copy(apps = it.apps.filter(onPhone::contains)) })
        val short = shortFolders(current, wanted)
        // The complete ones come first: a one-app folder has the first pick below.
        val reachable = wanted.copy(folders = wanted.folders.filter { f -> short.none { it.goal === f } } + short.map { it.withoutMissing })

        // Without renames the short ones take just the apps [shortFolders] found for them.
        val plain = steps(current, reachable, notRenamed = short.map { it.goal.name }.toSet())
        val dissolved = plain.filterIsInstance<Step.Dissolve>().map { it.folder }.toSet()
        val filed = plain.flatMap { step ->
            when (step) {
                is Step.AddToFolder -> step.apps
                is Step.CreateFolder -> step.apps
                else -> emptyList()
            }
        }

        /**
         * How many icons named [app] are outside any folder and not needed by [plain],
         * or by a folder that's only tried last, when the folders in [left] stay.
         */
        fun spare(app: String, left: Map<String, DrawerFolder>): Int =
            current.loose.count { it == app } - filed.count { it == app } -
                short.filter { it.onlyTried && it.withoutMissing !in left.values }.sumOf { f -> f.found.count { it == app } } +
                current.folders.filter { it.name in dissolved && it.name !in left }.sumOf { f -> f.apps.count { it == app } }

        val left = mutableMapOf<String, DrawerFolder>()
        for (goal in reachable.folders.filter { it.apps.size == 1 }) {
            val folder = current.folder(goal.name)
                ?: current.folders.firstOrNull { snapshot.folder(it.name) == null && it.name !in left && it.apps == goal.apps }
                ?: continue
            if (folder.name in dissolved && folder.apps.all { spare(it, left + (folder.name to goal)) >= 0 }) left[folder.name] = goal
        }
        val renames = left.filter { (name, goal) -> name != goal.name }.map { (name, goal) -> Step.RenameFolder(name, goal.name) }
        val adds = left.filter { (name, goal) -> goal.apps.single() !in current.folder(name)!!.apps }.values
            .groupBy { it.apps.single() }
            // Two folders can want apps of the same name: no more adds than there are icons.
            .flatMap { (app, goals) -> goals.take(maxOf(0, spare(app, left))) }
            .map { Step.AddToFolder(it.apps, it.name) }
        val sure = renames + plain.filterNot { it is Step.Dissolve && it.folder in left } + adds
        return Plan(sure, tries(current.after(sure), short))
    }

    /** A folder [undoPlan] may not get complete: [step] would put apps into it, but only [found] are seen outside. */
    private class ShortFolder(val goal: DrawerFolder, val step: Step, val found: List<String>, missing: List<String>, val sameName: Boolean) {
        /** Too few apps seen to make it (again), or no telling it from another folder of its name. */
        val onlyTried = step is Step.CreateFolder && (found.size < 2 || sameName)
        val withoutMissing = goal.copy(apps = if (onlyTried && sameName) emptyList() else goal.apps.minusEach(missing))
    }

    /** The folders for which [steps] needs more apps of a name than are outside any folder by then, in its order. */
    private fun shortFolders(current: DrawerLayout, wanted: DrawerLayout): List<ShortFolder> {
        val plan = steps(current, wanted)
        val dissolved = plan.filterIsInstance<Step.Dissolve>().map { it.folder }
        val outside = (current.loose + current.folders.filter { it.name in dissolved }.flatMap { it.apps }).toMutableList()
        val short = mutableListOf<ShortFolder>()
        for (step in plan) {
            val (name, apps) = when (step) {
                is Step.AddToFolder -> step.folder to step.apps
                is Step.CreateFolder -> step.name to step.apps
                else -> continue
            }
            val found = apps.filter(outside::remove)
            if (found.size == apps.size) continue
            val goal = wanted.folders.first { f -> f.name == name && f.apps.containsAll(apps) && short.none { it.goal === f } }
            val sameName = wanted.folders.count { it.name == name } > 1 || current.folders.count { it.name == name } > 1
            short += ShortFolder(goal, step, found, apps.minusEach(found), sameName)
        }
        return short
    }

    /**
     * Completes the [short] folders on [from], if their apps turn out to be there.
     * A folder that got to stay with other apps in it is broken up only once the
     * missing apps are in it, so they're sure to be there to make it again.
     */
    private fun tries(from: DrawerLayout, short: List<ShortFolder>): List<Step> {
        var now = from
        return short.flatMap { s ->
            val goal = s.goal
            val folder = now.folder(goal.name)
            val steps = if (folder == null || s.sameName) listOf(s.step) else buildList {
                goal.apps.minusEach(folder.apps).takeIf { it.isNotEmpty() }?.let { add(Step.AddToFolder(it, goal.name)) }
                if (!goal.apps.containsAll(folder.apps) && goal.apps.distinct().size >= 2) {
                    add(Step.Dissolve(goal.name))
                    add(Step.CreateFolder(goal.name, goal.apps))
                }
            }
            steps.also { now = now.after(it) }
        }
    }

    private fun List<String>.minusEach(apps: List<String>): List<String> = apps.fold(this) { rest, app -> rest - app }

    /** Whether [now] has the folders of [snapshot] exactly, as far as their apps are still on the phone. */
    fun isRestored(now: DrawerLayout, snapshot: DrawerLayout): Boolean {
        val onPhone = now.allApps.toSet()
        fun DrawerLayout.contents() = folders.map { f -> f.name to f.apps.filter(onPhone::contains).toSet() }.filter { it.second.isNotEmpty() }.toSet()
        return now.contents() == snapshot.contents()
    }
}
