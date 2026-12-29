package app.tidy.android.organize

import app.tidy.android.domain.Category
import app.tidy.android.domain.Category.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannerTest {
    // Shaped like a real phone's hand-made folders.
    private val categories = mapOf(
        "토스" to FINANCE, "카카오뱅크" to FINANCE, "카카오페이" to FINANCE, "KB Pay" to FINANCE,
        "브롤스타즈" to GAME, "Minecraft" to GAME,
        "Notion" to WORK, "Gmail" to WORK, "Claude" to WORK,
        "스타벅스" to SHOP, "CU" to SHOP,
        "해커스 토익" to EDU, "해커스 MP3" to EDU, "해커스ONE" to EDU,
        "WakeLink" to ETC, "Tidy" to ETC,
        "리마인더" to WORK, "캘린더" to WORK,
    )
    private val categoryOf: (String) -> Category? = { categories[it] }
    private val nameOf: (Category) -> String = { it.name.lowercase() }

    private val phone = DrawerLayout(
        folders = listOf(
            DrawerFolder("금융/결제", listOf("토스", "카카오뱅크", "카카오페이")),
            DrawerFolder("게임", listOf("브롤스타즈", "Minecraft")),
            DrawerFolder("생활/멤버십", listOf("스타벅스", "CU", "Notion")),
            DrawerFolder("할 일", listOf("리마인더", "캘린더", "Unknown")),
        ),
        loose = listOf("KB Pay", "해커스 토익", "해커스 MP3", "해커스ONE", "WakeLink", "Tidy", "Gmail", "Claude"),
    )

    @Test
    fun taxonomyFollowsTheMajority() {
        val t = Taxonomy.learn(phone, categoryOf)
        assertEquals("금융/결제", t[FINANCE])
        assertEquals("게임", t[GAME])
        assertEquals("생활/멤버십", t[SHOP]) // 2 of 3 is a majority
        // "할 일": 2 WORK of 2 known -> WORK; that's the user's call to make work apps go there.
        assertEquals("할 일", t[WORK])
    }

    @Test
    fun taxonomyIgnoresFoldersWithoutAMajority() {
        val mixed = DrawerLayout(listOf(DrawerFolder("잡동사니", listOf("토스", "Minecraft", "Notion"))), emptyList())
        assertTrue(Taxonomy.learn(mixed, categoryOf).isEmpty())
    }

    @Test
    fun keepFoldersFilesLooseAppsAndLeavesFoldersAlone() {
        val target = Planner.keepFolders(phone, categoryOf, nameOf)
        assertEquals(listOf("토스", "카카오뱅크", "카카오페이", "KB Pay"), target.folder("금융/결제")!!.apps)
        assertEquals(listOf("리마인더", "캘린더", "Unknown", "Gmail", "Claude"), target.folder("할 일")!!.apps)
        // Three EDU apps, no EDU folder: a new one.
        assertEquals(listOf("해커스 토익", "해커스 MP3", "해커스ONE"), target.folder("edu")!!.apps)
        // ETC never becomes a folder by itself in this mode.
        assertEquals(listOf("WakeLink", "Tidy"), target.loose)

        val steps = Planner.steps(phone, target)
        assertTrue(steps.none { it is Step.Dissolve })
        assertEquals(
            listOf(
                Step.AddToFolder(listOf("KB Pay"), "금융/결제"),
                Step.AddToFolder(listOf("Gmail", "Claude"), "할 일"),
                Step.CreateFolder("edu", listOf("해커스 토익", "해커스 MP3", "해커스ONE")),
            ),
            steps,
        )
    }

    @Test
    fun rebuildIgnoresTheUsersFolders() {
        val target = Planner.rebuild(phone, categoryOf, nameOf)
        assertEquals(
            listOf("work", "finance", "edu", "shop", "game", "etc"), // ties: Category order
            target.folders.map { it.name },
        )
        assertEquals(listOf("Unknown"), target.loose)
        val steps = Planner.steps(phone, target)
        // "게임" already holds exactly the game folder's apps: renamed, not rebuilt.
        assertEquals(listOf(Step.RenameFolder("게임", "game")), steps.filterIsInstance<Step.RenameFolder>())
        assertEquals(3, steps.count { it is Step.Dissolve })
        assertEquals(5, steps.count { it is Step.CreateFolder })
        assertTrue(steps.indexOfLast { it is Step.Dissolve } < steps.indexOfFirst { it is Step.CreateFolder })
    }

    @Test
    fun alreadySortedNeedsNoSteps() {
        val target = Planner.rebuild(phone, categoryOf, nameOf)
        val sorted = DrawerLayout(target.folders, target.loose)
        assertTrue(Planner.steps(sorted, Planner.rebuild(sorted, categoryOf, nameOf)).isEmpty())
    }

    @Test
    fun noFolderIsMadeForTwoAppsOfTheSameName() {
        val current = DrawerLayout(
            listOf(DrawerFolder("가", listOf("카카오톡", "토스")), DrawerFolder("나", listOf("카카오톡", "CU"))),
            emptyList(),
        )
        val social: (String) -> Category? = { if (it == "카카오톡") SOCIAL else categoryOf(it) }
        val target = Planner.edit(current, Planner.rebuild(current, social, nameOf), emptyMap(), emptyMap())
        assertEquals(listOf(Step.Dissolve("가"), Step.Dissolve("나")), Planner.steps(current, target))

        // The same for two copies outside any folder, as a run can leave them.
        val loose = current.after(Planner.steps(current, target))
        assertEquals(emptyList<Step>(), Planner.steps(loose, Planner.keepFolders(loose, social, nameOf)))
    }

    @Test
    fun thePreviewShowsOnlyWhatTheStepsMake() {
        val none = DrawerLayout(emptyList(), listOf("카카오톡", "토스", "카카오톡"))
        val twice = DrawerLayout(listOf(DrawerFolder("소셜", listOf("카카오톡", "카카오톡"))), listOf("토스"))
        val shownNone = Planner.shown(none, twice)
        assertEquals(emptyList<DrawerFolder>(), shownNone.folders)
        assertEquals(none.loose.sorted(), shownNone.loose.sorted())

        // One icon per name goes into a folder: the other copy stays outside.
        val three = DrawerLayout(emptyList(), listOf("카카오톡", "라인", "카카오톡"))
        val new = DrawerLayout(listOf(DrawerFolder("소셜", listOf("카카오톡", "카카오톡", "라인"))), emptyList())
        assertEquals(DrawerLayout(listOf(DrawerFolder("소셜", listOf("카카오톡", "라인"))), listOf("카카오톡")), Planner.shown(three, new))

        // A folder of one that only gets a new name is still there.
        val alone = DrawerLayout(listOf(DrawerFolder("혼자", listOf("카카오톡"))), listOf("카카오톡", "토스"))
        assertEquals(listOf(Step.RenameFolder("혼자", "소셜")), Planner.steps(alone, twice))
        assertEquals(
            DrawerLayout(listOf(DrawerFolder("소셜", listOf("카카오톡"))), listOf("토스", "카카오톡")),
            Planner.shown(alone, twice),
        )
    }

    @Test
    fun thePreviewKeepsEveryCopyOfAnAppMovedByHand() {
        // A hand edit moves a name, and the target holds it just once after that.
        val current = DrawerLayout(emptyList(), listOf("카카오톡", "토스", "카카오톡"))
        val moved = Planner.edit(current, current, mapOf("카카오톡" to null), emptyMap())
        assertEquals(current.loose.sorted(), Planner.shown(current, moved).loose.sorted())
    }

    @Test
    fun thePreviewShowsTheTargetAsItIsWhenNamesDiffer() {
        val target = Planner.edit(phone, Planner.rebuild(phone, categoryOf, nameOf), emptyMap(), emptyMap())
        assertEquals(target, Planner.shown(phone, target))
    }

    @Test
    fun thePreviewShowsBothCopiesInAFolderThatHasThem() {
        val current = DrawerLayout(listOf(DrawerFolder("톡", listOf("카카오톡", "카카오톡"))), listOf("메모"))
        assertEquals(current, Planner.shown(current, current))
    }

    // One 카카오톡 in a folder of its own and one outside, as with Dual Messenger.
    private val copies = DrawerLayout(
        listOf(DrawerFolder("혼자", listOf("카카오톡")), DrawerFolder("돈", listOf("토스", "KB Pay"))),
        listOf("카카오톡", "메모"),
    )
    private val copyCategories: (String) -> Category? = { if (it == "카카오톡" || it == "라인") SOCIAL else categoryOf(it) }

    @Test
    fun movingAnAppFromOutsideLeavesTheOneAppFolderOfItsNameAlone() {
        val proposed = Planner.keepFolders(copies, copyCategories, nameOf)
        val moved = Planner.edit(copies, proposed, mapOf("카카오톡" to "돈"), emptyMap())
        assertEquals(listOf(Step.AddToFolder(listOf("카카오톡"), "돈")), Planner.steps(copies, moved))
        assertEquals(
            DrawerLayout(listOf(copies.folders[0], DrawerFolder("돈", listOf("토스", "KB Pay", "카카오톡"))), listOf("메모")),
            Planner.shown(copies, moved),
        )
    }

    @Test
    fun anAppInTwoFoldersStaysThereWhenItIsNotKnownWhichIsMeant() {
        val both = DrawerLayout(copies.folders + DrawerFolder("친구", listOf("카카오톡", "라인")), listOf("메모"))
        assertEquals(both, Planner.edit(both, both, mapOf("카카오톡" to "돈"), emptyMap()))
    }

    /** What the preview shows after picking [app] in [from] and moving it to [to], one tap after another. */
    private fun tap(current: DrawerLayout, proposed: DrawerLayout, vararg taps: Triple<String, String?, String?>): DrawerLayout {
        fun shown(edits: Edits) = Planner.shown(current, Planner.edit(current, proposed, edits.moves, edits.renames, edits.staying))
        return shown(taps.fold(Edits()) { edits, (app, from, to) -> edits.moveApp(app, from, to, shown(edits)) })
    }

    @Test
    fun aMoveTakesTheCopyThatWasPicked() {
        val proposed = Planner.keepFolders(copies, copyCategories, nameOf)
        // Picked in its folder, which falls apart; the other copy stays outside.
        val picked = tap(copies, proposed, Triple("카카오톡", "혼자", "돈"))
        assertEquals(listOf(DrawerFolder("돈", listOf("토스", "KB Pay", "카카오톡"))), picked.folders)
        assertEquals(listOf("메모", "카카오톡"), picked.loose.sorted())
        // Picked outside, and put back outside from there.
        val same = listOf(
            tap(copies, proposed, Triple("카카오톡", null, "돈"), Triple("카카오톡", "돈", null)),
            // Picking the place it's in changes nothing.
            tap(copies, proposed, Triple("카카오톡", "혼자", "혼자")),
            tap(copies, proposed, Triple("카카오톡", null, null)),
        )
        for (shown in same) assertEquals(copies.folders to copies.loose.toSet(), shown.folders to shown.loose.toSet())
    }

    @Test
    fun bothCopiesCanBeMovedOneByOne() {
        val apps = DrawerLayout(emptyList(), listOf("카카오톡", "라인", "카카오톡", "토스", "KB Pay", "Notion", "Gmail"))
        val proposed = Planner.rebuild(apps, copyCategories, nameOf)
        val one = tap(apps, proposed, Triple("카카오톡", null, "finance"))
        assertEquals(setOf("카카오톡", "라인"), one.folder("social")?.apps?.toSet())
        assertEquals(setOf("토스", "KB Pay", "카카오톡"), one.folder("finance")!!.apps.toSet())
        val two = tap(apps, proposed, Triple("카카오톡", null, "finance"), Triple("카카오톡", "social", "work"))
        assertEquals(setOf("Notion", "Gmail", "카카오톡"), two.folder("work")!!.apps.toSet())
        assertEquals(setOf("토스", "KB Pay", "카카오톡"), two.folder("finance")?.apps?.toSet())
        assertEquals(listOf("라인"), two.loose)
    }

    @Test
    fun aLateRebuildFilesNoMoreCopiesThanThereAre() {
        val target = DrawerLayout(
            listOf(DrawerFolder("social", listOf("라인", "카카오톡")), DrawerFolder("일", listOf("Notion", "Gmail", "카카오톡"))),
            emptyList(),
        )
        assertEquals(target, Planner.fit(DrawerLayout(emptyList(), listOf("카카오톡", "카카오톡", "라인", "Notion", "Gmail")), target))
        // One copy is gone since the preview; the other is in 일, which keeps it.
        val now = DrawerLayout(listOf(DrawerFolder("일", listOf("카카오톡"))), listOf("라인", "Notion", "Gmail"))
        assertEquals(listOf(Step.AddToFolder(listOf("Notion", "Gmail"), "일")), Planner.steps(now, Planner.fit(now, target)))
    }

    @Test
    fun aFolderCanTakeTheNameOfOneThatWillNotBeMade() {
        // social would hold two 카카오톡 and nothing else: it isn't made, and the preview doesn't show it.
        val apps = DrawerLayout(emptyList(), listOf("카카오톡", "카카오톡", "토스", "KB Pay"))
        val proposed = Planner.keepFolders(apps, copyCategories, nameOf)
        val shown = Planner.shown(apps, Planner.edit(apps, proposed, emptyMap(), emptyMap()))
        assertEquals(listOf("finance"), shown.folders.map { it.name })
        val edits = Edits().renameFolder("finance", "social", shown.folders.map { it.name }.toSet())
        val renamed = Planner.edit(apps, proposed, edits.moves, edits.renames)
        assertEquals(listOf(Step.CreateFolder("social", listOf("토스", "KB Pay"))), Planner.steps(apps, renamed))
        assertEquals(listOf(DrawerFolder("social", listOf("토스", "KB Pay"))), Planner.shown(apps, renamed).folders)
    }

    @Test
    fun undoRestoresTheSnapshot() {
        val after = Planner.rebuild(phone, categoryOf, nameOf)
        val back = Planner.steps(after, phone)
        assertEquals(listOf(Step.RenameFolder("game", "게임")), back.filterIsInstance<Step.RenameFolder>())
        assertEquals(5, back.count { it is Step.Dissolve })
        assertEquals(
            phone.folders.filter { it.name != "게임" }.map { Step.CreateFolder(it.name, it.apps) },
            back.filterIsInstance<Step.CreateFolder>(),
        )
    }

    @Test
    fun aFolderWithTheRightAppsIsRenamedNotRebuilt() {
        // Seen on the phone: the folder got made but its name didn't stick.
        val current = DrawerLayout(listOf(DrawerFolder("", listOf("토스", "카카오뱅크"))), listOf("Minecraft"))
        val target = DrawerLayout(listOf(DrawerFolder("금융/결제", listOf("카카오뱅크", "토스"))), listOf("Minecraft"))
        assertEquals(listOf(Step.RenameFolder("", "금융/결제")), Planner.steps(current, target))
    }

    @Test
    fun appsGoneFromThePhoneAreSkipped() {
        val target = DrawerLayout(listOf(DrawerFolder("금융/결제", listOf("토스", "카카오뱅크", "카카오페이", "Deleted"))), emptyList())
        val current = DrawerLayout(emptyList(), listOf("토스", "카카오뱅크", "카카오페이"))
        assertEquals(listOf(Step.CreateFolder("금융/결제", listOf("토스", "카카오뱅크", "카카오페이"))), Planner.steps(current, target))
    }

    @Test
    fun previewEditsMoveAndRename() {
        val target = Planner.rebuild(phone, categoryOf, nameOf)
        val edited = Planner.edit(
            phone,
            target,
            moves = mapOf("Notion" to "finance", "Minecraft" to null),
            renames = mapOf("finance" to "돈", "work" to "  "),
        )
        assertEquals(setOf("토스", "카카오뱅크", "카카오페이", "KB Pay", "Notion"), edited.folder("돈")!!.apps.toSet())
        assertTrue("Minecraft" in edited.loose)
        // A blank rename keeps the name; a folder left with one app falls apart.
        assertTrue(edited.folder("work") != null)
        assertEquals(null, edited.folder("game"))
        assertTrue("브롤스타즈" in edited.loose)
    }

    @Test
    fun keepingFoldersNeverDissolvesAFolderThatAlreadyHeldOneApp() {
        // One label is all that's read from a folder holding an app and its Dual Messenger copy.
        val current = DrawerLayout(
            folders = listOf(DrawerFolder("돈", listOf("토스")), DrawerFolder("게임", listOf("브롤스타즈", "Minecraft"))),
            loose = listOf("Tidy"),
        )
        val proposed = Planner.keepFolders(current, categoryOf, nameOf)
        val untouched = Planner.edit(current, proposed, emptyMap(), emptyMap())
        assertEquals(current, untouched)
        assertEquals(emptyList<Step>(), Planner.steps(current, untouched))

        // Edits elsewhere, or picking the folder the app is already in, don't dissolve it either.
        val moved = Planner.edit(current, proposed, mapOf("Tidy" to "게임", "토스" to "돈"), emptyMap())
        assertEquals(listOf(Step.AddToFolder(listOf("Tidy"), "게임")), Planner.steps(current, moved))
    }

    @Test
    fun takingBackTidysAdditionLeavesTheUsersOneAppFolderAlone() {
        val current = DrawerLayout(
            folders = listOf(DrawerFolder("돈", listOf("토스")), DrawerFolder("게임", listOf("브롤스타즈", "Minecraft"))),
            loose = listOf("KB Pay", "Tidy"),
        )
        val proposed = Planner.keepFolders(current, categoryOf, nameOf)
        assertEquals(listOf("토스", "KB Pay"), proposed.folder("돈")!!.apps)

        val outside = Planner.edit(current, proposed, mapOf("KB Pay" to null), emptyMap())
        assertEquals(emptyList<Step>(), Planner.steps(current, outside))
    }

    @Test
    fun movingTidysAdditionToAnotherFolderLeavesTheUsersOneAppFolderAlone() {
        val current = DrawerLayout(
            folders = listOf(DrawerFolder("돈", listOf("토스")), DrawerFolder("게임", listOf("브롤스타즈", "Minecraft"))),
            loose = listOf("KB Pay", "Tidy"),
        )
        val proposed = Planner.keepFolders(current, categoryOf, nameOf)
        val elsewhere = Planner.edit(current, proposed, mapOf("KB Pay" to "게임"), emptyMap())
        assertEquals(listOf(Step.AddToFolder(listOf("KB Pay"), "게임")), Planner.steps(current, elsewhere))

        // Taking the user's own app out instead still dissolves the folder.
        val ownAppOut = Planner.edit(current, proposed, mapOf("토스" to null), emptyMap())
        assertEquals(null, ownAppOut.folder("돈"))
    }

    @Test
    fun previewEditStillDissolvesAOneAppFolderWhoseAppIsMovedOut() {
        val current = DrawerLayout(listOf(DrawerFolder("돈", listOf("토스"))), listOf("Tidy"))
        val emptied = Planner.edit(current, current, mapOf("토스" to null), emptyMap())
        assertEquals(DrawerLayout(emptyList(), listOf("Tidy", "토스")), emptied)

        // Swapping its only app would need a new one-app folder, which One UI can't make.
        val swapped = Planner.edit(current, current, mapOf("토스" to null, "Tidy" to "돈"), emptyMap())
        assertEquals(emptyList<DrawerFolder>(), swapped.folders)
        assertEquals(setOf("토스", "Tidy"), swapped.loose.toSet())
    }

    // A "keep" preview applied after the screen was read again.
    private val previewed = DrawerLayout(
        folders = listOf(DrawerFolder("돈", listOf("토스")), DrawerFolder("게임", listOf("브롤스타즈", "Minecraft"))),
        loose = listOf("KB Pay", "해커스 토익", "해커스 MP3", "Tidy"),
    )
    private val previewTarget = Planner.edit(previewed, Planner.keepFolders(previewed, categoryOf, nameOf), emptyMap(), emptyMap())

    /** The same preview after taking back Tidy's KB Pay -> 돈. */
    private val takenBack = Planner.edit(previewed, previewTarget, mapOf("KB Pay" to null), emptyMap())

    /** Applies the preview to [now]; no app may be lost. */
    private fun applyLate(now: DrawerLayout, target: DrawerLayout = previewTarget): DrawerLayout {
        val result = now.after(Planner.steps(now, Planner.rebase(previewed, target, now)))
        assertEquals(now.allApps.sorted(), result.allApps.sorted())
        return result
    }

    @Test
    fun aOneAppFolderRenamedSinceThePreviewIsKept() {
        val now = previewed.copy(folders = listOf(DrawerFolder("지갑", listOf("토스")), previewed.folders[1]))
        for (target in listOf(takenBack, previewTarget)) {
            val result = applyLate(now, target)
            assertEquals(now.folders, result.folders.take(2))
            // The rest of the preview still happens.
            assertEquals(listOf("해커스 토익", "해커스 MP3"), result.folder("edu")!!.apps)
            assertEquals(listOf("KB Pay", "Tidy"), result.loose)
        }
    }

    @Test
    fun aOneAppFolderWhoseAppChangedSinceThePreviewIsKept() {
        val now = DrawerLayout(
            folders = listOf(DrawerFolder("돈", listOf("KB Pay")), previewed.folders[1]),
            loose = listOf("토스", "해커스 토익", "해커스 MP3", "Tidy"),
        )
        for (target in listOf(takenBack, previewTarget)) assertEquals(now.folders, applyLate(now, target).folders.take(2))
    }

    @Test
    fun aFolderCutDownToOneAppSinceThePreviewIsKept() {
        // The preview moved one of two apps out of three; the other two were taken out by hand since.
        val before = DrawerLayout(listOf(DrawerFolder("일", listOf("Notion", "Gmail", "Claude"))), listOf("Tidy"))
        val target = Planner.edit(before, before, mapOf("Notion" to null), emptyMap())
        val now = DrawerLayout(listOf(DrawerFolder("일", listOf("Notion"))), listOf("Gmail", "Claude", "Tidy"))
        assertEquals(emptyList<Step>(), Planner.steps(now, Planner.rebase(before, target, now)))
    }

    @Test
    fun latePreviewLeavesAppsThatShareANameWhereTheyAre() {
        val before = DrawerLayout(
            listOf(DrawerFolder("대화", listOf("텔레그램")), DrawerFolder("친구", listOf("카카오톡", "라인", "배민"))),
            listOf("카카오톡", "Gmail"),
        )
        val target = DrawerLayout(
            listOf(DrawerFolder("대화", listOf("텔레그램", "카카오톡", "Gmail")), before.folders[1]),
            emptyList(),
        )
        val now = before.copy(loose = before.loose + "CU")
        assertEquals(listOf(Step.AddToFolder(listOf("Gmail"), "대화")), Planner.steps(now, Planner.rebase(before, target, now)))
    }

    @Test
    fun lateRebuildStillEmptiesAFolderLeftWithOneApp() {
        // Z, meant to stay in "game" with A, was uninstalled since the preview.
        val now = DrawerLayout(listOf(DrawerFolder("game", listOf("A", "B", "C"))), listOf("X", "Y"))
        val target = DrawerLayout(listOf(DrawerFolder("game", listOf("A", "Z")), DrawerFolder("tools", listOf("B", "C", "X", "Y"))), emptyList())
        assertEquals(
            listOf(Step.Dissolve("game"), Step.CreateFolder("tools", listOf("B", "C", "X", "Y"))),
            Planner.steps(now, target),
        )
    }

    @Test
    fun latePreviewStillAppliesInFull() {
        assertEquals(previewTarget, Planner.rebase(previewed, previewTarget, previewed))
        // An unrelated change (a new app) doesn't get in the way.
        val now = previewed.copy(loose = previewed.loose + "CU")
        val result = applyLate(now)
        assertEquals(listOf("토스", "KB Pay"), result.folder("돈")!!.apps)
        assertEquals(listOf("해커스 토익", "해커스 MP3"), result.folder("edu")!!.apps)
        assertEquals(listOf("Tidy", "CU"), result.loose)
    }

    @Test
    fun latePreviewStillDissolvesAOneAppFolderTheUserEmptied() {
        val emptied = Planner.edit(previewed, previewTarget, mapOf("토스" to null), emptyMap())
        val now = previewed.copy(loose = previewed.loose + "CU")
        val result = applyLate(now, emptied)
        assertEquals(null, result.folder("돈"))
        assertTrue("토스" in result.loose)
    }

    @Test
    fun aOneAppFolderTheUserAddedToSinceThePreviewIsKept() {
        // The preview empties 돈 (into a new folder, one of the user's, or none); CU was put in 돈 since.
        for (folder in listOf("edu", "게임", null)) {
            val emptied = Planner.edit(previewed, previewTarget, mapOf("토스" to folder), emptyMap())
            assertEquals(null, emptied.folder("돈"))
            val now = previewed.copy(folders = listOf(DrawerFolder("돈", listOf("토스", "CU")), previewed.folders[1]))
            val result = applyLate(now, emptied)
            assertEquals(now.folders, result.folders.take(2))
            // The rest of the preview still happens.
            assertEquals(listOf("해커스 토익", "해커스 MP3"), result.folder("edu")!!.apps)
        }
    }

    @Test
    fun aOneAppFolderIsNotDissolvedForANewFolderThatCannotBeMadeAnyMore() {
        val before = DrawerLayout(
            listOf(DrawerFolder("돈", listOf("토스")), DrawerFolder("책", listOf("리디"))),
            listOf("해커스 토익", "해커스 MP3"),
        )
        val target = DrawerLayout(listOf(DrawerFolder("edu", listOf("해커스 토익", "해커스 MP3", "토스", "리디"))), emptyList())
        // 토스 can't leave 돈 any more, and the other two were filed by hand: 리디 alone doesn't make a folder.
        val now = DrawerLayout(
            listOf(DrawerFolder("돈", listOf("토스", "CU")), DrawerFolder("책", listOf("리디")), DrawerFolder("공부", listOf("해커스 토익", "해커스 MP3"))),
            emptyList(),
        )
        assertEquals(emptyList<Step>(), Planner.steps(now, Planner.rebase(before, target, now)))
    }

    @Test
    fun aOneAppFolderIsNotMade() {
        val target = DrawerLayout(listOf(DrawerFolder("x", listOf("토스", "Deleted"))), emptyList())
        assertTrue(Planner.steps(DrawerLayout(emptyList(), listOf("토스")), target).isEmpty())
    }

    @Test
    fun previewEditTrimsRenameSoSubsequentMovesAndRenamesStillMatch() {
        // Mobile keyboards commonly append a trailing space after autocomplete.
        val proposed = Planner.keepFolders(phone, categoryOf, nameOf)
        val initialNames = proposed.folders.map { it.name }.toSet()

        var edits = Edits().renameFolder("edu", " 공부 ", initialNames)
        assertEquals(mapOf("edu" to "공부"), edits.renames)

        val afterFirstRename = Planner.edit(phone, proposed, edits.moves, edits.renames)
        assertTrue(afterFirstRename.folder("공부") != null)

        // Moving an app into the renamed folder must land inside it, not fall out to loose.
        edits = edits.moveApp("Tidy", "공부")
        val afterMove = Planner.edit(phone, proposed, edits.moves, edits.renames)
        assertTrue("Tidy" in afterMove.folder("공부")!!.apps)
        assertTrue("Tidy" !in afterMove.loose)

        // Renaming the same folder a second time must update it and keep moved apps inside.
        val currentNames = afterMove.folders.map { it.name }.toSet()
        edits = edits.renameFolder("공부", "학원 ", currentNames)
        val afterSecondRename = Planner.edit(phone, proposed, edits.moves, edits.renames)
        assertEquals(null, afterSecondRename.folder("공부"))
        assertTrue("Tidy" in afterSecondRename.folder("학원")!!.apps)

        // Reverting back to the proposed name clears the rename entry.
        edits = edits.renameFolder("학원", "edu", afterSecondRename.folders.map { it.name }.toSet())
        assertTrue(edits.renames.isEmpty())
    }

    @Test
    fun previewEditRejectsDuplicateFolderNames() {
        val proposed = Planner.keepFolders(phone, categoryOf, nameOf)
        val taken = proposed.folders.map { it.name }.toSet()

        // Edits rejects renaming a new folder to an existing folder's name (even with padding spaces).
        val edits = Edits().renameFolder("edu", " 게임 ", taken)
        assertTrue(edits.renames.isEmpty())

        // Planner.edit itself also refuses colliding renames regardless of folder order.
        val editedKeep = Planner.edit(phone, proposed, emptyMap(), mapOf("edu" to "게임"))
        assertEquals(editedKeep.folders.size, editedKeep.folders.map { it.name }.toSet().size)
        assertEquals(listOf("브롤스타즈", "Minecraft"), editedKeep.folder("게임")!!.apps)
        assertEquals(listOf("해커스 토익", "해커스 MP3", "해커스ONE"), editedKeep.folder("edu")!!.apps)

        // Colliding with an unrenamed folder that appears later in the list.
        val layout = DrawerLayout(
            folders = listOf(DrawerFolder("A", listOf("토스", "카카오뱅크")), DrawerFolder("B", listOf("브롤스타즈", "Minecraft"))),
            loose = emptyList(),
        )
        val laterCollision = Planner.edit(layout, layout, emptyMap(), mapOf("A" to "B"))
        assertEquals(listOf("A", "B"), laterCollision.folders.map { it.name })

        // Two folders renamed to the same new name: first keeps it, second reverts.
        val doubleRename = Planner.edit(layout, layout, emptyMap(), mapOf("A" to "공유", "B" to "공유"))
        assertEquals(listOf("공유", "B"), doubleRename.folders.map { it.name })

        // Chain where a third folder claims the name of a folder whose own rename collided.
        val triple = DrawerLayout(
            folders = listOf(
                DrawerFolder("A", listOf("토스", "카카오뱅크")),
                DrawerFolder("B", listOf("브롤스타즈", "Minecraft")),
                DrawerFolder("C", listOf("Notion", "Gmail")),
            ),
            loose = emptyList(),
        )
        val chainCollision = Planner.edit(triple, triple, emptyMap(), mapOf("A" to "X", "B" to "X", "C" to "B"))
        assertEquals(listOf("X", "B", "C"), chainCollision.folders.map { it.name })

        // Valid swaps and chains are preserved.
        val swapped = Planner.edit(layout, layout, emptyMap(), mapOf("A" to "B", "B" to "A"))
        assertEquals(listOf("B", "A"), swapped.folders.map { it.name })
        val chained = Planner.edit(layout, layout, emptyMap(), mapOf("A" to "C", "B" to "A"))
        assertEquals(listOf("C", "A"), chained.folders.map { it.name })

        // Pre-existing duplicate folder names do not prevent resolving later rename collisions.
        val withPreexistingDup = DrawerLayout(
            folders = listOf(
                DrawerFolder("dup", listOf("토스", "카카오뱅크")),
                DrawerFolder("dup", listOf("스타벅스", "CU")),
                DrawerFolder("A", listOf("브롤스타즈", "Minecraft")),
                DrawerFolder("B", listOf("Notion", "Gmail")),
            ),
            loose = emptyList(),
        )
        val afterDupCollision = Planner.edit(withPreexistingDup, withPreexistingDup, emptyMap(), mapOf("A" to "B"))
        assertEquals(listOf("dup", "dup", "A", "B"), afterDupCollision.folders.map { it.name })
        val collideWithDup = Planner.edit(withPreexistingDup, withPreexistingDup, emptyMap(), mapOf("A" to "dup"))
        assertEquals(listOf("dup", "dup", "A", "B"), collideWithDup.folders.map { it.name })
    }

    @Test
    fun previewEditIgnoresBlankRenameAndStaleDissolvedRename() {
        val layout = DrawerLayout(
            folders = listOf(
                DrawerFolder("", listOf("토스", "카카오뱅크")),
                DrawerFolder("edu", listOf("해커스 토익", "해커스 MP3")),
                DrawerFolder("work", listOf("Notion", "Gmail")),
            ),
            loose = listOf("Tidy"),
        )
        // Blank rename must not store "" and hijack moves meant for an unnamed folder.
        var edits = Edits().renameFolder("edu", "   ", layout.folders.map { it.name }.toSet())
        assertTrue(edits.renames.isEmpty())
        edits = edits.moveApp("Tidy", "")
        val afterMoveToUnnamed = Planner.edit(layout, layout, edits.moves, edits.renames)
        assertTrue("Tidy" in afterMoveToUnnamed.folder("")!!.apps)

        // Rename "edu" to "내 폴더", dissolve "edu" by moving an app out, then rename "work" to "내 폴더".
        edits = Edits().renameFolder("edu", "내 폴더", layout.folders.map { it.name }.toSet())
        edits = edits.moveApp("해커스 토익", null)
        val afterDissolve = Planner.edit(layout, layout, edits.moves, edits.renames)
        assertEquals(null, afterDissolve.folder("내 폴더"))

        edits = edits.renameFolder("work", "내 폴더", afterDissolve.folders.map { it.name }.toSet())
        edits = edits.moveApp("Tidy", "내 폴더")
        val finalLayout = Planner.edit(layout, layout, edits.moves, edits.renames)
        assertEquals(1, finalLayout.folders.count { it.name == "내 폴더" })
        assertEquals(setOf("Notion", "Gmail", "Tidy"), finalLayout.folder("내 폴더")!!.apps.toSet())
    }

    @Test
    fun previewEditIgnoresMovesForAppsNotInTarget() {
        val proposed = Planner.rebuild(phone, categoryOf, nameOf)
        val edited = Planner.edit(
            phone,
            proposed,
            moves = mapOf("UninstalledApp" to "game", "GhostLoose" to null, "Minecraft" to null),
            renames = emptyMap(),
        )
        assertTrue("UninstalledApp" !in edited.allApps)
        assertTrue("GhostLoose" !in edited.allApps)
        // Without the ghost app inflating its size, the 1-app "game" folder dissolves as expected.
        assertEquals(null, edited.folder("game"))
        assertTrue("브롤스타즈" in edited.loose)
    }

    @Test
    fun stepsAfterCollidingRenameDoNotMergeIntoExistingFolder() {
        val proposed = Planner.keepFolders(phone, categoryOf, nameOf)
        val edited = Planner.edit(phone, proposed, emptyMap(), mapOf("edu" to "게임"))
        val steps = Planner.steps(phone, edited)
        // "edu" stays a separate new folder instead of silently adding EDU apps into "게임".
        assertTrue(steps.none { it is Step.AddToFolder && it.folder == "게임" })
        assertTrue(steps.any { it is Step.CreateFolder && it.name == "edu" })
        val after = phone.after(steps)
        assertEquals(edited.folders.map { it.name to it.apps.toSet() }.toSet(), after.folders.map { it.name to it.apps.toSet() }.toSet())
        assertEquals(edited.loose.toSet(), after.loose.toSet())
    }
}

class LayoutCodecTest {
    @Test
    fun roundTrips() {
        val layout = DrawerLayout(
            listOf(DrawerFolder("금융/결제", listOf("토스", "KB Pay")), DrawerFolder("빈 이름 ,", listOf("a, b", "c"))),
            listOf("Tidy"),
        )
        assertEquals(layout, LayoutCodec.decode(LayoutCodec.encode(layout)))
        assertEquals(DrawerLayout(emptyList(), emptyList()), LayoutCodec.decode(LayoutCodec.encode(DrawerLayout(emptyList(), emptyList()))))
        assertEquals(null, LayoutCodec.decode("garbage"))
    }
}
