package app.tidy.android.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.tidy.android.TidyApplication
import app.tidy.android.data.NewAppMode
import app.tidy.android.data.SettingsRepository
import app.tidy.android.oneui.Organizer
import app.tidy.android.organize.DrawerFolder
import app.tidy.android.organize.DrawerLayout
import app.tidy.android.organize.Edits
import app.tidy.android.organize.Planner
import app.tidy.android.organize.Step
import app.tidy.android.organize.UndoRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** How to organize: file loose apps into the user's folders, or start over. */
enum class Mode { KEEP, REBUILD }

/** [target] is what applying plans for; [shown] is what that will make of it, for the screen. */
data class Preview(val current: DrawerLayout, val target: DrawerLayout, val steps: List<Step>) {
    val shown: DrawerLayout = Planner.shown(current, target)

    val newFolders: Set<String> get() = shown.folders.map { it.name }.toSet() - current.folders.map { it.name }.toSet()

    /** The apps each place (folder name, null = outside any) gets that it doesn't have now; two of a name are two moves. */
    private val arrivals: Map<String?, List<String>> by lazy {
        fun DrawerLayout.at(place: String?) = if (place == null) loose else folders.filter { it.name == place }.flatMap { it.apps }
        (shown.folders.map { it.name } + null).associateWith { place ->
            current.at(place).fold(shown.at(place)) { rest, app -> rest - app }
        }
    }

    /** How many icons end up somewhere other than where they are now. */
    val movedCount: Int get() = arrivals.values.sumOf { it.size }

    /** The folders that get an app they don't have now. */
    val changedFolders: List<DrawerFolder> get() = shown.folders.filter { arrivalsIn(it.name).isNotEmpty() }

    fun arrivalsIn(place: String?): Set<String> = arrivals[place].orEmpty().toSet()
}

class TidyViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = SettingsRepository(app)
    private val repo = (app as TidyApplication).apps

    val work = Organizer.work
    val lastRead = Organizer.lastRead
    val undoSnapshot: StateFlow<DrawerLayout?> = settings.undoSnapshot.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val newAppMode: StateFlow<NewAppMode> = settings.newAppMode.stateIn(viewModelScope, SharingStarted.Eagerly, NewAppMode.ASK)

    val mode = MutableStateFlow(Mode.KEEP)
    val edits = MutableStateFlow(Edits())

    val preview: StateFlow<Preview?> = combine(lastRead, repo.apps, settings.folderNames, mode, edits) { current, apps, _, mode, edits ->
        if (current == null || apps == null) return@combine null
        val categoryOf = Organizer.categoryOf(apps)
        val nameOf = Organizer.nameOf(getApplication())
        val proposed = when (mode) {
            Mode.KEEP -> Planner.keepFolders(current, categoryOf, nameOf)
            Mode.REBUILD -> Planner.rebuild(current, categoryOf, nameOf)
        }
        val target = Planner.edit(current, proposed, edits.moves, edits.renames, edits.staying)
        Preview(current, target, Planner.steps(current, target))
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun setMode(m: Mode) {
        mode.value = m
        edits.value = Edits()
    }

    /** Moves the [app] shown in the folder [from] to the folder [to] (null = outside any). */
    fun moveApp(app: String, from: String?, to: String?) {
        val shown = preview.value?.shown ?: return
        edits.value = edits.value.moveApp(app, from, to, shown)
    }

    fun renameFolder(from: String, to: String) {
        val taken = preview.value?.shown?.folders?.map { it.name }?.toSet().orEmpty()
        edits.value = edits.value.renameFolder(from, to, taken)
    }

    fun read(): Boolean {
        edits.value = Edits()
        return Organizer.read()
    }

    fun apply(): Boolean {
        val previewed = preview.value ?: return false
        // Rebuilding replaces the folders whatever they are by then; keeping them has to respect new changes.
        val keep = mode.value == Mode.KEEP
        return Organizer.apply { now -> if (keep) Planner.rebase(previewed.current, previewed.target, now) else Planner.fit(now, previewed.target) }
    }

    fun undo() {
        viewModelScope.launch { Organizer.undo(getApplication()) }
    }

    /** Drops the undo snapshot without restoring it. */
    fun forgetUndo() {
        viewModelScope.launch { settings.save(UndoRecord(snapshot = null, lastRunFinished = true)) }
    }

    fun stop() = Organizer.stop()

    fun setNewAppMode(m: NewAppMode) {
        viewModelScope.launch { settings.setNewAppMode(m) }
    }
}
