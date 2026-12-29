package app.tidy.android.organize

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * An apps screen in memory, with the same rules One UI enforces. Icons can
 * share a name (Dual Messenger); a step moves one icon per name, as
 * [OneUiDrawer][app.tidy.android.oneui.OneUiDrawer] ticks them.
 */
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
            layout.folders.map { if (it.name == folder) it.copy(apps = it.apps + apps.distinct()) else it },
            without(apps),
        )
        true
    }

    override suspend fun createFolder(name: String, apps: List<String>): Boolean = act(Step.CreateFolder(name, apps)) {
        if (!layout.loose.containsAll(apps) || apps.distinct().size < 2) return@act false
        layout = DrawerLayout(layout.folders + DrawerFolder(name, apps.distinct()), without(apps))
        true
    }

    private fun without(apps: List<String>): List<String> {
        val loose = layout.loose.toMutableList()
        apps.distinct().forEach(loose::remove)
        return loose
    }

    private fun act(step: Step, block: () -> Boolean): Boolean {
        if (step == failOn) return false
        return block().also { if (it) done += step }
    }
}

/** The undo record in memory; [log] tells when it was written, among the steps. */
class FakeStore(var record: UndoRecord = UndoRecord(null, true), val log: MutableList<String> = mutableListOf()) : UndoStore {
    override suspend fun load() = record

    override suspend fun save(record: UndoRecord) {
        yield() // Writing takes a while; a cancelled caller doesn't get to it.
        this.record = record
        log += "finished=${record.lastRunFinished}"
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
        val result = Executor(drawer).run(Plan(Planner.steps(before, target)))
        assertEquals(RunResult.Done, result)
        assertEquals(target.folders.map { it.name to it.apps.toSet() }, drawer.layout.folders.map { it.name to it.apps.toSet() })
        assertEquals(target.loose.toSet(), drawer.layout.loose.toSet())
    }

    @Test
    fun predictedLayoutMatchesWhatTheScreenEndsUpAs() = runBlocking {
        val steps = Planner.steps(before, target)
        val drawer = FakeDrawer(before)
        Executor(drawer).run(Plan(steps))
        assertEquals(drawer.layout, before.after(steps))
    }

    @Test
    fun undoGetsBackToTheSnapshot() = runBlocking {
        val drawer = FakeDrawer(before)
        Executor(drawer).run(Plan(Planner.steps(before, target)))
        Executor(drawer).run(Plan(Planner.steps(drawer.layout, before)))
        assertEquals(before.folders.map { it.name to it.apps.toSet() }, drawer.layout.folders.map { it.name to it.apps.toSet() })
    }

    /** Runs [steps] on a fake phone; every one has to land and no app may go missing. */
    private fun run(from: DrawerLayout, steps: List<Step>): DrawerLayout = runBlocking {
        val drawer = FakeDrawer(from)
        assertEquals(RunResult.Done, Executor(drawer).run(Plan(steps)))
        assertEquals(from.allApps.sorted(), drawer.layout.allApps.sorted())
        assertEquals(drawer.layout, from.after(steps))
        drawer.layout
    }

    private fun organize(from: DrawerLayout, to: DrawerLayout) = run(from, Planner.steps(from, to))

    /**
     * Undoes on a fake phone that looks like [phone], planned on what a [read]
     * makes of it. Everything sure has to land; [except] is the unsure step that doesn't.
     */
    private fun undo(phone: DrawerLayout, snapshot: DrawerLayout, read: DrawerLayout = phone, except: Step? = null): DrawerLayout = runBlocking {
        val drawer = FakeDrawer(phone)
        assertEquals(except?.let(RunResult::DoneExcept) ?: RunResult.Done, Executor(drawer).run(Planner.undoPlan(read, snapshot)))
        assertEquals(phone.allApps.sorted(), drawer.layout.allApps.sorted())
        drawer.layout
    }

    /** What reading [layout] gives: apps of the same name in one place are seen as one. */
    private fun read(layout: DrawerLayout) =
        DrawerLayout(layout.folders.map { it.copy(apps = it.apps.distinct()) }, layout.loose.distinct())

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

    // Two icons named 카카오톡 (an app and its Dual Messenger copy), each in a folder of its own.
    private val twoCopies = DrawerLayout(
        listOf(DrawerFolder("대화", listOf("카카오톡", "텔레그램")), DrawerFolder("친구", listOf("카카오톡", "라인", "밴드")), DrawerFolder("게임", listOf("체스", "바둑"))),
        listOf("메모"),
    )

    @Test
    fun undoGoesOnWhenOneOfTwoAppsOfTheSameNameIsGone() {
        val now = DrawerLayout(emptyList(), listOf("카카오톡", "텔레그램", "라인", "밴드", "체스", "바둑", "메모"))
        assertEquals(
            setOf(DrawerFolder("대화", listOf("카카오톡", "텔레그램")), DrawerFolder("친구", listOf("라인", "밴드")), DrawerFolder("게임", listOf("체스", "바둑"))),
            undo(now, twoCopies, except = Step.AddToFolder(listOf("카카오톡"), "친구")).folders.toSet(),
        )
    }

    @Test
    fun undoLeavesAnAppOfTheSameNameInTheFolderTheUserPutItIn() {
        // The user put both in 대화: it can't be taken out for 친구, so 친구 goes without.
        val now = DrawerLayout(
            listOf(DrawerFolder("대화", listOf("카카오톡", "텔레그램", "카카오톡")), DrawerFolder("친구", listOf("라인", "밴드"))),
            listOf("체스", "바둑", "메모"),
        )
        val undone = undo(now, twoCopies, except = Step.AddToFolder(listOf("카카오톡"), "친구"))
        assertEquals(now.folders, undone.folders.take(2))
        assertEquals(setOf("체스", "바둑"), undone.folder("게임")!!.apps.toSet())
    }

    @Test
    fun undoKeepsAFolderItCouldNotMakeAgainWithoutItsSecondCopy() {
        val before = DrawerLayout(
            listOf(DrawerFolder("대화", listOf("카카오톡", "텔레그램")), DrawerFolder("친구", listOf("카카오톡", "라인"))),
            listOf("메모"),
        )
        // One copy was uninstalled after 메모 had been added to 친구.
        val now = DrawerLayout(
            listOf(DrawerFolder("대화", listOf("카카오톡", "텔레그램")), DrawerFolder("친구", listOf("라인", "메모"))),
            emptyList(),
        )
        assertEquals(now, undo(now, before, except = Step.AddToFolder(listOf("카카오톡"), "친구")))
    }

    @Test
    fun undoGivesAOneAppFolderItsNameBackBeforeOneThatIsShortOfApps() {
        val before = DrawerLayout(
            listOf(DrawerFolder("친구", listOf("카카오톡", "라인")), DrawerFolder("대화", listOf("카카오톡")), DrawerFolder("일", listOf("라인", "Gmail"))),
            emptyList(),
        )
        // One copy of 라인 is gone, and the other is in 일: 친구 can't be made again.
        val now = DrawerLayout(
            listOf(DrawerFolder("톡", listOf("카카오톡")), DrawerFolder("일", listOf("라인", "Gmail"))),
            listOf("카카오톡"),
        )
        assertEquals(
            now.copy(folders = listOf(DrawerFolder("대화", listOf("카카오톡")), now.folders[1])),
            undo(now, before, except = Step.CreateFolder("친구", listOf("카카오톡", "라인"))),
        )
    }

    @Test
    fun undoBringsBothCopiesBackWhenTheScreenReadsThemAsOne() {
        // Organizing stopped right after breaking up the folders: both copies are outside, read as one.
        val pair = DrawerLayout(
            listOf(DrawerFolder("대화", listOf("카카오톡", "텔레그램")), DrawerFolder("친구", listOf("카카오톡", "라인"))),
            listOf("메모"),
        )
        for (before in listOf(pair, twoCopies)) {
            val phone = before.after(before.folders.map { Step.Dissolve(it.name) })
            assertEquals(2, phone.loose.count { it == "카카오톡" })
            val undone = undo(phone, before, read = read(phone))
            assertEquals(true, Planner.isRestored(undone, before))
            assertEquals(before.loose, undone.loose)
        }
    }

    @Test
    fun undoDoesNotTurnAOneAppFolderIntoOneThatIsShortOfApps() {
        val before = DrawerLayout(
            listOf(DrawerFolder("대화", listOf("카카오톡", "텔레그램")), DrawerFolder("친구", listOf("카카오톡", "라인", "밴드")), DrawerFolder("일", listOf("라인"))),
            emptyList(),
        )
        // 일 now holds just what's seen of 친구, but it can't be made again.
        val phone = DrawerLayout(listOf(DrawerFolder("일", listOf("라인", "밴드"))), listOf("카카오톡", "텔레그램", "카카오톡", "라인", "밴드"))
        val undone = undo(phone, before, read = read(phone))
        assertEquals(phone.folders.single(), undone.folder("일"))
        assertEquals(setOf("카카오톡", "라인", "밴드"), undone.folder("친구")!!.apps.toSet())
    }

    @Test
    fun undoBreaksUpAFolderOnlyOnceTheAppItIsShortOfIsInIt() {
        val before = DrawerLayout(
            listOf(DrawerFolder("대화", listOf("카카오톡", "텔레그램")), DrawerFolder("친구", listOf("카카오톡", "라인"))),
            listOf("메모"),
        )
        // 친구 has 메모 in it, which can't be taken out without making 친구 again, and that takes the second 카카오톡.
        val phone = DrawerLayout(listOf(DrawerFolder("친구", listOf("라인", "메모"))), listOf("카카오톡", "텔레그램", "카카오톡"))
        assertEquals(
            Plan(
                sure = listOf(Step.CreateFolder("대화", listOf("카카오톡", "텔레그램"))),
                unsure = listOf(
                    Step.AddToFolder(listOf("카카오톡"), "친구"),
                    Step.Dissolve("친구"),
                    Step.CreateFolder("친구", listOf("카카오톡", "라인")),
                ),
            ),
            Planner.undoPlan(read(phone), before),
        )
        val undone = undo(phone, before, read = read(phone))
        assertEquals(true, Planner.isRestored(undone, before))
        assertEquals(listOf("메모"), undone.loose)
    }

    @Test
    fun theOtherAppOfTheSameNameIsStillThereAfterARun() {
        val before = DrawerLayout(listOf(DrawerFolder("대화", listOf("카카오톡", "텔레그램")), DrawerFolder("일", listOf("Gmail"))), listOf("카카오톡"))
        // The preview's move is by name, so 대화 loses its copy too; only one of them can go into 일.
        val after = organize(before, DrawerLayout(listOf(DrawerFolder("일", listOf("Gmail", "카카오톡"))), listOf("텔레그램")))
        assertEquals(listOf("카카오톡", "텔레그램"), after.loose)
        // So 대화 comes back without breaking up 일, which couldn't be made again.
        val undone = undo(after, before)
        assertEquals(setOf("카카오톡", "텔레그램"), undone.folder("대화")!!.apps.toSet())
        assertEquals(listOf("Gmail", "카카오톡"), undone.folder("일")!!.apps)
    }

    @Test
    fun organizingAfterAnUndoDoneInPartIsUndoneToWhatItStartedFrom() {
        // One 카카오톡 is gone, so the undo is done except for it, and its snapshot is still there.
        val now = DrawerLayout(emptyList(), listOf("카카오톡", "텔레그램", "라인", "밴드", "체스", "바둑", "메모"))
        val result = runBlocking { Executor(FakeDrawer(now)).run(Planner.undoPlan(now, twoCopies)) }
        assertEquals(RunResult.DoneExcept(Step.AddToFolder(listOf("카카오톡"), "친구")), result)

        // Then the user makes folders of their own, one of them with a single app, and organizes.
        val own = DrawerLayout(
            listOf(DrawerFolder("내 대화", listOf("카카오톡", "텔레그램", "밴드")), DrawerFolder("혼자", listOf("메모"))),
            listOf("라인", "체스", "바둑"),
        )
        val snapshot = snapshotToKeep(older = twoCopies, lastRunFinished = result.finished, current = own)
        val organized = organize(own, DrawerLayout(own.folders + DrawerFolder("게임", listOf("체스", "바둑")), listOf("라인")))
        val undone = undo(organized, snapshot)
        assertEquals(own.folders, undone.folders)
        assertEquals(own.loose.toSet(), undone.loose.toSet())
    }

    @Test
    fun retryingAfterARunThatStoppedOrFailedKeepsTheOlderSnapshot() {
        val step = Step.Dissolve("금융")
        for (halfway in listOf(RunResult.Stopped(1, 3), RunResult.Failed(step, 1, 3))) {
            assertEquals(before, snapshotToKeep(older = before, lastRunFinished = halfway.finished, current = target))
        }
        assertEquals(target, snapshotToKeep(older = before, lastRunFinished = RunResult.Done.finished, current = target))
        // Nothing older to keep, as after an undo that brought everything back.
        assertEquals(target, snapshotToKeep(older = null, lastRunFinished = false, current = target))
    }

    @Test
    fun aRunWithNothingToDoLeavesAHalfDoneRunHalfDone() = runBlocking {
        val nothing = Plan(emptyList())
        val result = Executor(FakeDrawer(target)).run(nothing)
        for (finishedBefore in listOf(false, true)) {
            val finished = lastRunFinishedAfter(nothing, result) ?: finishedBefore
            assertEquals(finishedBefore, finished)
        }
        // So the next run that does something still keeps the snapshot from before the one that stopped.
        val finished = lastRunFinishedAfter(nothing, result) ?: false
        assertEquals(before, snapshotToKeep(older = before, lastRunFinished = finished, current = target))
        assertEquals(true, lastRunFinishedAfter(Plan(Planner.steps(before, target)), RunResult.Done))
    }

    /**
     * Runs [plan] on [drawer] the way the service does, but the service or the
     * whole app is gone after [cutAfter] steps: nothing after that runs.
     */
    private fun cutOff(drawer: FakeDrawer, store: FakeStore, plan: Plan, undo: Boolean, cutAfter: Int) = runBlocking {
        runCatching {
            store.recording(plan, drawer.layout, undo) {
                Executor(drawer).run(plan, onProgress = { done, _ ->
                    store.log += "step $done"
                    if (done == cutAfter) throw CancellationException("cut off")
                })
            }
        }.also { assertEquals(true, it.isFailure) }
    }

    private fun organize(drawer: FakeDrawer, store: FakeStore, to: DrawerLayout) = runBlocking {
        val plan = Plan(Planner.steps(drawer.layout, to))
        store.recording(plan, drawer.layout, undo = false) { Executor(drawer).run(plan) }
    }

    @Test
    fun aRunCutOffAnywhereKeepsTheSnapshotItStartedFrom() {
        val plan = Plan(Planner.steps(before, target))
        val earlier = DrawerLayout(emptyList(), before.allApps)
        for (cutAfter in 0 until plan.steps.size) {
            // The run before this one finished, so its snapshot makes way for this one's.
            val store = FakeStore(UndoRecord(earlier, lastRunFinished = true))
            val drawer = FakeDrawer(before)
            cutOff(drawer, store, plan, undo = false, cutAfter)
            assertEquals(UndoRecord(before, lastRunFinished = false), store.record)
            // It was on disk before the first step: the app may be gone at any time.
            assertEquals(listOf("finished=false", "step 0"), store.log.take(2))

            // Organizing the half-done screen, once that finishes, still undoes to the original.
            organize(drawer, store, target)
            assertEquals(UndoRecord(before, lastRunFinished = true), store.record)
            // After that, a run is undone to what it started from again.
            organize(drawer, store, before)
            assertEquals(target.folders.toSet(), store.record.snapshot!!.folders.toSet())
        }
    }

    @Test
    fun anUndoCutOffAnywhereKeepsItsSnapshot() {
        val organized = before.after(Planner.steps(before, target))
        val plan = Planner.undoPlan(organized, before)
        for (cutAfter in 0 until plan.steps.size) {
            val store = FakeStore(UndoRecord(before, lastRunFinished = true))
            val drawer = FakeDrawer(organized)
            cutOff(drawer, store, plan, undo = true, cutAfter)
            assertEquals(UndoRecord(before, lastRunFinished = false), store.record)
            assertEquals("finished=false", store.log.first())
            organize(drawer, store, DrawerLayout(listOf(DrawerFolder("전부", before.allApps)), emptyList()))
            assertEquals(before, store.record.snapshot)
        }
    }

    @Test
    fun aRunWithNothingToDoLeavesTheRecordAlone() = runBlocking {
        for (record in listOf(UndoRecord(before, false), UndoRecord(before, true), UndoRecord(null, true))) {
            val store = FakeStore(record)
            store.recording(Plan(emptyList()), target, undo = false) { assertEquals(record, store.record); RunResult.Done }
            assertEquals(record, store.record)
        }
    }

    @Test
    fun anUndoClearsTheSnapshotOnlyWhenEverythingLanded() = runBlocking {
        val plan = Plan(Planner.steps(target, before))
        val step = plan.steps.last()
        val results = listOf(RunResult.Done, RunResult.DoneExcept(step), RunResult.Failed(step, 1, 2), RunResult.Stopped(1, 2))
        val records = results.map { result -> FakeStore(UndoRecord(before, true)).also { it.recording(plan, target, undo = true) { result } }.record }
        assertEquals(listOf(UndoRecord(null, true), UndoRecord(before, true), UndoRecord(before, false), UndoRecord(before, false)), records)
    }

    @Test
    fun theEndOfARunIsStoredEvenIfTheServiceIsUnboundJustThen() = runBlocking {
        val store = FakeStore()
        launch {
            store.recording(Plan(Planner.steps(before, target)), before, undo = false) {
                currentCoroutineContext().cancel()
                RunResult.Done
            }
        }.join()
        assertEquals(UndoRecord(before, lastRunFinished = true), store.record)
    }

    @Test
    fun undoGivesAOneAppFolderItsNameBackFromANewFolder() {
        // Sorting renamed social, holding one 메모, to work, and made a new social.
        val before = DrawerLayout(listOf(DrawerFolder("social", listOf("메모"))), listOf("메모", "라인", "카카오톡"))
        val after = organize(before, DrawerLayout(listOf(DrawerFolder("work", listOf("메모", "메모")), DrawerFolder("social", listOf("라인", "카카오톡"))), emptyList()))
        assertEquals(listOf(DrawerFolder("work", listOf("메모")), DrawerFolder("social", listOf("라인", "카카오톡"))), after.folders)
        val undone = undo(after, before)
        assertEquals(before.folders, undone.folders)
        assertEquals(before.loose.sorted(), undone.loose.sorted())

        // The same when the new one is a folder of the user's under another name.
        val renamed = DrawerLayout(listOf(before.folders[0], DrawerFolder("친구", listOf("라인", "카카오톡"))), listOf("메모"))
        assertEquals(renamed.folders.toSet(), undo(after, renamed).folders.toSet())
    }

    @Test
    fun undoDoesNotBreakUpAOneAppFolderForItsName() {
        // 돈 was renamed to 지갑, and another one-app folder has its name now: that couldn't be made again.
        val before = DrawerLayout(listOf(DrawerFolder("돈", listOf("토스"))), listOf("KB Pay"))
        val now = DrawerLayout(listOf(DrawerFolder("지갑", listOf("토스")), DrawerFolder("돈", listOf("KB Pay"))), emptyList())
        assertEquals(listOf(DrawerFolder("돈", listOf("KB Pay", "토스"))), undo(now, before).folders)
    }

    @Test
    fun undoKeepsAFolderOfTwoAppsOfTheSameNameThatTheRunAddedTo() {
        val before = DrawerLayout(listOf(DrawerFolder("톡", listOf("카카오톡", "카카오톡"))), listOf("메모"))
        val after = organize(before, DrawerLayout(listOf(DrawerFolder("톡", listOf("카카오톡", "카카오톡", "메모"))), emptyList()))
        assertEquals(after, undo(after, before))
    }

    @Test
    fun stopsAtTheFirstFailedStep() = runBlocking {
        val steps = Planner.steps(before, target)
        val bad = steps[1]
        val drawer = FakeDrawer(before, failOn = bad)
        val result = Executor(drawer).run(Plan(steps))
        assertEquals(RunResult.Failed(bad, 1, steps.size), result)
        assertEquals(listOf(steps[0]), drawer.done)
    }

    @Test
    fun anUnsureStepThatFailsStillLeavesTheRestDone() = runBlocking {
        val steps = Planner.steps(before, target)
        val drawer = FakeDrawer(before, failOn = steps[1])
        val result = Executor(drawer).run(Plan(sure = steps.take(1), unsure = steps.drop(1)))
        assertEquals(RunResult.DoneExcept(steps[1]), result)
        assertEquals(listOf(steps[0]), drawer.done)
    }

    @Test
    fun stopsWhenAsked() = runBlocking {
        val steps = Planner.steps(before, target)
        var calls = 0
        val result = Executor(FakeDrawer(before)).run(Plan(steps), shouldStop = { calls++ == 2 })
        assertEquals(RunResult.Stopped(2, steps.size), result)
    }
}
