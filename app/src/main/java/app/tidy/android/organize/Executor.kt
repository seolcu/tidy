package app.tidy.android.organize

/**
 * Does things to the apps screen. The real one ([OneUiDrawer][app.tidy.android.oneui.OneUiDrawer])
 * drives One UI's apps screen through accessibility; tests use a fake.
 * Each call returns whether the screen ended up as intended.
 */
interface DrawerDriver {
    suspend fun read(): DrawerLayout?
    suspend fun dissolve(folder: String): Boolean
    suspend fun rename(from: String, to: String): Boolean
    suspend fun addToFolder(apps: List<String>, folder: String): Boolean
    suspend fun createFolder(name: String, apps: List<String>): Boolean
}

sealed interface RunResult {
    data object Done : RunResult
    data class Stopped(val done: Int, val total: Int) : RunResult
    /** [step] didn't land; nothing after it was tried. */
    data class Failed(val step: Step, val done: Int, val total: Int) : RunResult
    /** Everything sure was done, but [step], one of [Plan.unsure], didn't land; nothing after it was tried. */
    data class DoneExcept(val step: Step) : RunResult

    /** Whether the run came to its end, rather than leaving things half done. */
    val finished: Boolean get() = this is Done || this is DoneExcept
}

/**
 * What undo goes back to once a run has organized [current]: [current] itself,
 * unless the last run didn't finish. Then [current] is only half done, and the
 * [older] snapshot, from before that run, stays.
 */
fun snapshotToKeep(older: DrawerLayout?, lastRunFinished: Boolean, current: DrawerLayout): DrawerLayout =
    older.takeUnless { lastRunFinished } ?: current

/**
 * What to remember about whether the last run finished, after [plan] ran with
 * [result]; null to leave it as it was. A run with nothing to do says nothing
 * about an earlier one that stopped halfway.
 */
fun lastRunFinishedAfter(plan: Plan, result: RunResult): Boolean? = result.finished.takeIf { plan.steps.isNotEmpty() }

/**
 * Runs a plan one step at a time and stops at the first step that doesn't
 * land -- carrying on from an unexpected screen could scatter apps -- or
 * when [shouldStop] turns true between steps.
 */
class Executor(private val driver: DrawerDriver) {

    suspend fun run(
        plan: Plan,
        shouldStop: () -> Boolean = { false },
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): RunResult {
        val steps = plan.steps
        onProgress(0, steps.size)
        steps.forEachIndexed { i, step ->
            if (shouldStop()) return RunResult.Stopped(i, steps.size)
            val ok = when (step) {
                is Step.Dissolve -> driver.dissolve(step.folder)
                is Step.RenameFolder -> driver.rename(step.from, step.to)
                is Step.AddToFolder -> driver.addToFolder(step.apps, step.folder)
                is Step.CreateFolder -> driver.createFolder(step.name, step.apps)
            }
            if (!ok) return if (i < plan.sure.size) RunResult.Failed(step, i, steps.size) else RunResult.DoneExcept(step)
            onProgress(i + 1, steps.size)
        }
        return RunResult.Done
    }
}
