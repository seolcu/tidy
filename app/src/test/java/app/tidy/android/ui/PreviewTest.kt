package app.tidy.android.ui

import app.tidy.android.organize.DrawerFolder
import app.tidy.android.organize.DrawerLayout
import app.tidy.android.organize.Planner
import app.tidy.android.organize.Step
import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewTest {
    private fun preview(current: DrawerLayout, target: DrawerLayout) = Preview(current, target, Planner.steps(current, target))

    @Test
    fun aFolderThatGetsASecondCopyOfAnAppIsShown() {
        val often = DrawerFolder("자주", listOf("카카오톡", "토스", "체스"))
        val current = DrawerLayout(listOf(often, DrawerFolder("친구", listOf("라인", "밴드"))), listOf("카카오톡"))
        val friends = DrawerFolder("친구", listOf("라인", "밴드", "카카오톡"))
        val p = preview(current, DrawerLayout(listOf(often, friends), emptyList()))
        assertEquals(listOf(Step.AddToFolder(listOf("카카오톡"), "친구")), p.steps)
        assertEquals(listOf(friends), p.changedFolders)
        assertEquals(1, p.movedCount)
        // It's new in 친구 only, not where the other copy already was.
        assertEquals(listOf(emptySet(), setOf("카카오톡"), emptySet()), listOf("자주", "친구", null).map(p::arrivalsIn))
    }

    @Test
    fun everyIconThatEndsUpElsewhereCounts() {
        val current = DrawerLayout(
            listOf(DrawerFolder("대화", listOf("카카오톡", "라인")), DrawerFolder("친구", listOf("카카오톡", "밴드")), DrawerFolder("돈", listOf("토스", "KB"))),
            listOf("메모"),
        )
        // 대화 and 친구 fall apart, 돈 gets 메모.
        val p = preview(current, DrawerLayout(listOf(DrawerFolder("돈", listOf("토스", "KB", "메모"))), listOf("카카오톡", "라인", "카카오톡", "밴드")))
        assertEquals(5, p.movedCount)
        assertEquals(listOf("돈"), p.changedFolders.map { it.name })
        assertEquals(setOf("카카오톡", "라인", "밴드"), p.arrivalsIn(null))
    }
}
