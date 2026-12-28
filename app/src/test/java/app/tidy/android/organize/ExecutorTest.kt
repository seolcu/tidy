package app.tidy.android.organize

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** An apps screen in memory, with the same rules One UI enforces. */
class FakeDrawer(var layout: DrawerLayout, private val failOn: Step? = null) : DrawerDriver {
    val done = mutableListOf<Step>()

    override suspend fun read() = layout

    override suspend fun dissolve(folder: String): Boolean = act(Step.Dissolve(folder)) {
        val f = layout.folder(folder) ?: return@act false
        layout = DrawerLayout(layout.folders - f, layout.loose + f.apps)
        true
    }

    override suspend fun rename(from: String, to: String): Boolean = act(Step.RenameFolder(from, to)) {
        if (layout.folder(from) == null || layout.folder(to) != null) return@act false
        layout = layout.copy(folders = layout.folders.map { if (it.name == from) it.copy(name = to) else it })
        true
    }

    override suspend fun addToFolder(apps: List<String>, folder: String): Boolean = act(Step.AddToFolder(apps, folder)) {
        if (!layout.loose.containsAll(apps) || layout.folder(folder) == null) return@act false
        layout = DrawerLayout(
            layout.folders.map { if (it.name == folder) it.copy(apps = it.apps + apps) else it },
            layout.loose - apps.toSet(),
        )
        true
    }

    override suspend fun createFolder(name: String, apps: List<String>): Boolean = act(Step.CreateFolder(name, apps)) {
        if (!layout.loose.containsAll(apps)) return@act false
        layout = DrawerLayout(layout.folders + DrawerFolder(name, apps), layout.loose - apps.toSet())
        true
    }

    private fun act(step: Step, block: () -> Boolean): Boolean {
        if (step == failOn) return false
        return block().also { if (it) done += step }
    }
}

class ExecutorTest {
    private val before = DrawerLayout(
        folders = listOf(DrawerFolder("금융", listOf("토스", "카카오뱅크")), DrawerFolder("잡동사니", listOf("Minecraft", "Notion"))),
        loose = listOf("KB Pay", "브롤스타즈", "Gmail"),
    )
    private val target = DrawerLayout(
        folders = listOf(
            DrawerFolder("금융", listOf("토스", "카카오뱅크", "KB Pay")),
            DrawerFolder("게임", listOf("Minecraft", "브롤스타즈")),
        ),
        loose = listOf("Notion", "Gmail"),
    )

    @Test
    fun runningThePlanReachesTheTarget() = runBlocking {
        val drawer = FakeDrawer(before)
        val result = Executor(drawer).run(Planner.steps(before, target))
        assertEquals(RunResult.Done, result)
        assertEquals(target.folders.map { it.name to it.apps.toSet() }, drawer.layout.folders.map { it.name to it.apps.toSet() })
        assertEquals(target.loose.toSet(), drawer.layout.loose.toSet())
    }

    @Test
    fun predictedLayoutMatchesWhatTheScreenEndsUpAs() = runBlocking {
        val steps = Planner.steps(before, target)
        val drawer = FakeDrawer(before)
        Executor(drawer).run(steps)
        assertEquals(drawer.layout, before.after(steps))
    }

    @Test
    fun undoGetsBackToTheSnapshot() = runBlocking {
        val drawer = FakeDrawer(before)
        Executor(drawer).run(Planner.steps(before, target))
        Executor(drawer).run(Planner.steps(drawer.layout, before))
        assertEquals(before.folders.map { it.name to it.apps.toSet() }, drawer.layout.folders.map { it.name to it.apps.toSet() })
    }

    /** Runs [steps] on a fake phone; every one has to land and no app may go missing. */
    private fun run(from: DrawerLayout, steps: List<Step>): DrawerLayout = runBlocking {
        val drawer = FakeDrawer(from)
        assertEquals(RunResult.Done, Executor(drawer).run(steps))
        assertEquals(from.allApps.sorted(), drawer.layout.allApps.sorted())
        assertEquals(drawer.layout, from.after(steps))
        drawer.layout
    }

    private fun organize(from: DrawerLayout, to: DrawerLayout) = run(from, Planner.steps(from, to))
    private fun undo(from: DrawerLayout, snapshot: DrawerLayout) = run(from, Planner.undoSteps(from, snapshot))

    @Test
    fun undoKeepsAOneAppFolderThatTheRunAddedTo() {
        val before = DrawerLayout(listOf(DrawerFolder("돈", listOf("토스"))), listOf("KB Pay", "Tidy"))
        val after = organize(before, DrawerLayout(listOf(DrawerFolder("돈", listOf("토스", "KB Pay"))), listOf("Tidy")))
        // KB Pay can't be taken out again, but the folder must not be lost.
        assertEquals(after, undo(after, before))
        assertEquals(false, Planner.isRestored(after, before))
    }

    @Test
    fun undoPutsAppsBackIntoTheirOwnFoldersFirst() {
        val bank = listOf("KB", "신한", "하나", "우리", "기업", "메모", "노트")
        val before = DrawerLayout(listOf(DrawerFolder("금융", listOf("토스")), DrawerFolder("은행", bank)), listOf("CU"))
        val after = organize(
            before,
            DrawerLayout(listOf(DrawerFolder("금융", listOf("토스", "CU") + bank.take(5)), DrawerFolder("은행", bank.drop(5))), emptyList()),
        )
        val undone = undo(after, before)
        assertEquals(bank.toSet(), undone.folder("은행")!!.apps.toSet())
        assertEquals(setOf("토스", "CU"), undone.loose.toSet())
    }

    @Test
    fun undoLeavesAFolderTheRunDidNotTouchAloneWhenAppNamesRepeat() {
        for (friends in listOf(listOf("카카오톡"), listOf("카카오톡", "라인", "배민"))) {
            val before = DrawerLayout(listOf(DrawerFolder("대화", listOf("텔레그램")), DrawerFolder("친구", friends)), listOf("카카오톡"))
            val after = organize(
                before,
                DrawerLayout(listOf(DrawerFolder("대화", listOf("텔레그램", "카카오톡")), DrawerFolder("친구", friends)), emptyList()),
            )
            assertEquals(after, undo(after, before))
        }
    }

    @Test
    fun undoRenamesBackAOneAppFolderRenamedSince() {
        val before = DrawerLayout(listOf(DrawerFolder("돈", listOf("토스"))), listOf("Tidy"))
        val renamed = DrawerLayout(listOf(DrawerFolder("지갑", listOf("토스"))), listOf("Tidy"))
        assertEquals(before, undo(renamed, before))
        assertEquals(true, Planner.isRestored(before, before))
    }

    @Test
    fun stopsAtTheFirstFailedStep() = runBlocking {
        val steps = Planner.steps(before, target)
        val bad = steps[1]
        val drawer = FakeDrawer(before, failOn = bad)
        val result = Executor(drawer).run(steps)
        assertEquals(RunResult.Failed(bad, 1, steps.size), result)
        assertEquals(listOf(steps[0]), drawer.done)
    }

    @Test
    fun stopsWhenAsked() = runBlocking {
        val steps = Planner.steps(before, target)
        var calls = 0
        val result = Executor(FakeDrawer(before)).run(steps, shouldStop = { calls++ == 2 })
        assertEquals(RunResult.Stopped(2, steps.size), result)
    }
}
