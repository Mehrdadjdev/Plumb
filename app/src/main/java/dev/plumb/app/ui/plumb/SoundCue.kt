package dev.plumb.app.ui.plumb

/** Short audio feedback for user actions. Room updates and restores stay silent. */
enum class SoundCue { PLACE, WARN, TICK, STEP, DONE }

/** Plays [SoundCue]s; the platform layer supplies the real player. */
interface SoundPlayer {
    fun play(cue: SoundCue)
    fun release() {}
}

object NoSound : SoundPlayer {
    override fun play(cue: SoundCue) = Unit
}

/** Picks the cue for a user event by comparing the state before and after it. */
fun soundCueFor(old: PlumbUiState, new: PlumbUiState, event: PlumbEvent): SoundCue? {
    when (event) {
        is PlumbEvent.RoomUpdated, is PlumbEvent.ScanStatusChanged, is PlumbEvent.RestoreLayout -> return null
        else -> Unit
    }
    val moreConflicts = new.conflicts.size > old.conflicts.size
    return when {
        event is PlumbEvent.AutoFillWall && new.units.size > old.units.size -> SoundCue.DONE
        event is PlumbEvent.AutoFillWall -> SoundCue.WARN
        new.doneSteps.size > old.doneSteps.size ->
            if (new.plan.steps.isNotEmpty() && new.doneSteps.size >= new.plan.steps.size) SoundCue.DONE else SoundCue.STEP
        moreConflicts -> SoundCue.WARN
        new.units.size > old.units.size -> SoundCue.PLACE
        new.services.size > old.services.size -> SoundCue.PLACE
        old.pendingServiceStart == null && new.pendingServiceStart != null -> SoundCue.TICK
        new.units != old.units -> SoundCue.TICK
        else -> null
    }
}
