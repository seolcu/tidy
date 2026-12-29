package app.tidy.android.oneui

import android.content.Context
import android.os.SystemClock
import app.tidy.android.TidyApplication
import app.tidy.android.data.AppEntry
import app.tidy.android.data.SettingsRepository
import app.tidy.android.domain.Category
import app.tidy.android.organize.DrawerLayout
import app.tidy.android.organize.Planner
import app.tidy.android.organize.RunResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** What Tidy is doing to the apps screen right now. */
sealed interface Work {
    data object Idle : Work
    data object Reading : Work
    data class Organizing(val done: Int, val total: Int) : Work
    /** The last run ended; shown until the next one starts. */
    data class Finished(
        val result: RunResult,
        val undo: Boolean,
        /** An undo that couldn't bring back every folder as it was (see [Planner.undoSteps]). */
        val partial: Boolean = false,
    ) : Work
    /** The apps screen couldn't be read (not One UI's, or it looked unexpected). */
    data object ReadFailed : Work
}

/**
 * The app-wide face of the organizer: what the UI calls and observes. The
 * screen work itself runs in [OrganizerService], which has to be turned on
 * in Accessibility settings first ([ready]).
 */
object Organizer {
    private val _work = MutableStateFlow<Work>(Work.Idle)
    val work: StateFlow<Work> = _work.asStateFlow()

    private val _lastRead = MutableStateFlow<DrawerLayout?>(null)
    /** The apps screen as last read or left by a run; null until read once. */
    val lastRead: StateFlow<DrawerLayout?> = _lastRead.asStateFlow()

    @Volatile
    private var stopRequested = false

    private val _ready = MutableStateFlow(false)
    /** Whether the accessibility service is connected; follows it being turned on or off. */
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    internal fun setReady(value: Boolean) {
        _ready.value = value
    }

    val busy: Boolean get() = work.value is Work.Reading || work.value is Work.Organizing

    internal fun setWork(work: Work) {
        _work.value = work
    }

    @Volatile
    private var lastReadAt = 0L

    internal fun setLastRead(layout: DrawerLayout?) {
        _lastRead.value = layout
        lastReadAt = if (layout == null) 0 else SystemClock.elapsedRealtime()
    }

    /**
     * The last read if it's recent enough to plan on without reading again
     * (the usual case: read, look at the preview, apply). Should the screen
     * have changed meanwhile, the first step that doesn't match stops the run.
     */
    internal fun freshRead(): DrawerLayout? =
        lastRead.value?.takeIf { SystemClock.elapsedRealtime() - lastReadAt < FRESH_MS }

    private const val FRESH_MS = 10 * 60 * 1000L

    internal fun consumeStop(): Boolean = stopRequested

    /** Opens One UI's apps screen, reads every folder, and comes back to Tidy. */
    fun read(): Boolean {
        val service = OrganizerService.instance ?: return false
        if (busy) return false
        service.read()
        return true
    }

    /**
     * Changes the apps screen into what [target] makes of its current layout
     * (read again if the last read is old, so it may not be the previewed one).
     */
    fun apply(target: (current: DrawerLayout) -> DrawerLayout): Boolean {
        val service = OrganizerService.instance ?: return false
        if (busy) return false
        stopRequested = false
        service.organize { current -> Planner.steps(current, target(current)) }
        return true
    }

    /** Puts the apps screen back the way it was before the last run. */
    suspend fun undo(context: Context): Boolean {
        val service = OrganizerService.instance ?: return false
        if (busy) return false
        val snapshot = SettingsRepository(context).undoSnapshot.first() ?: return false
        // Both copies of a Dual Messenger app count: the list covers every profile.
        val apps = (context.applicationContext as TidyApplication).apps.apps.first { it != null }.orEmpty()
        val installed = apps.groupingBy { it.label }.eachCount()
        stopRequested = false
        service.organize(undoTo = snapshot) { current -> Planner.undoSteps(current, snapshot) { installed[it] ?: 0 } }
        return true
    }

    fun stop() {
        stopRequested = true
    }

    /** One UI label -> Tidy category, from the apps installed on the phone. */
    fun categoryOf(apps: List<AppEntry>): (String) -> Category? {
        val byLabel = apps.groupBy { it.label }.mapValues { (_, es) -> es.first().autoCategory }
        return { label -> byLabel[label] }
    }

    suspend fun nameOf(context: Context): (Category) -> String {
        val names = SettingsRepository(context).folderNames.first()
        return { c -> names[c] ?: context.getString(c.label) }
    }

    /**
     * Where a newly installed app should go: the user's folder for its
     * category, judged from the last read of the apps screen. Null when
     * there's no fitting folder (or the screen was never read).
     */
    fun folderForNewApp(context: Context, label: String): String? {
        val layout = lastRead.value ?: return null
        val apps = (context.applicationContext as TidyApplication).apps.apps.value ?: return null
        val categoryOf = categoryOf(apps)
        val withNew = layout.copy(loose = layout.loose + label)
        val target = Planner.keepFolders(withNew, categoryOf, nameOf = { "" }, minNewFolder = Int.MAX_VALUE)
        return target.folders.firstOrNull { label in it.apps && layout.folder(it.name) != null }?.name
    }
}
