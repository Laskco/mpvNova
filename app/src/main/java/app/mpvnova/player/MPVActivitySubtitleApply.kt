package app.mpvnova.player

internal fun MPVActivity.applySubScaleProperty() {
    mpvSetPropertyDouble("sub-scale", SUB_SCALE_STEPS[subtitleState.subScaleLevel])
}

internal fun MPVActivity.applySubPosProperty(async: Boolean = false) {
    val position = (SUB_POSITION_STEPS[subtitleState.subPosLevel] - subtitleState.subtitleControlsOffsetPercent)
        .coerceIn(SUB_POSITION_MIN_PERCENT, SUB_POSITION_MAX_PERCENT)
    if (async) {
        mpvCommandFireAndForget("set", "sub-pos", position.toString())
    } else {
        mpvSetPropertyInt("sub-pos", position)
    }
}

internal fun MPVActivity.applySecondaryPosProperty() {
    mpvSetPropertyInt("secondary-sub-pos", SUB_POSITION_STEPS[subtitleState.secondaryPosLevel])
}

internal fun MPVActivity.adjustSubScale(delta: Int): MediaPickerDialog.ValueState {
    val maxLevel = SUB_SCALE_STEPS.lastIndex
    subtitleState.subScaleLevel = (subtitleState.subScaleLevel + delta).coerceIn(0, maxLevel)
    applySubScaleProperty()
    writeSettings()
    showToast(
        getString(R.string.btn_sub_scale),
        getSubScaleLabel()
    )
    return currentSubScaleState()
}

internal fun MPVActivity.adjustSubPos(delta: Int): MediaPickerDialog.ValueState {
    val maxLevel = SUB_POSITION_STEPS.lastIndex
    subtitleState.subPosLevel = (subtitleState.subPosLevel + delta).coerceIn(0, maxLevel)
    applySubPosProperty()
    writeSettings()
    showToast(getString(R.string.btn_sub_pos), getSubPosLabel())
    return currentSubPosState()
}

internal fun MPVActivity.adjustSecondaryPos(delta: Int): MediaPickerDialog.ValueState {
    // Defensive — canDecrease/canIncrease should grey this out already.
    if (psc.secondarySid == -1) return currentSecondaryPosState()
    val maxLevel = SUB_POSITION_STEPS.lastIndex
    subtitleState.secondaryPosLevel = (subtitleState.secondaryPosLevel + delta).coerceIn(0, maxLevel)
    applySecondaryPosProperty()
    writeSettings()
    showToast(getString(R.string.btn_secondary_pos), getSecondaryPosLabel())
    return currentSecondaryPosState()
}

internal fun MPVActivity.adjustSecondarySub(delta: Int): MediaPickerDialog.ValueState {
    val available = availableSecondarySubTracks()
    if (available.isEmpty()) {
        return currentSecondarySubState()
    }
    // Off (-1) → track1 → … → trackN → Off. Lets the user step through
    // every non-primary track instead of being stuck on mpv's auto-pick.
    val cycle = listOf(-1) + available.map { it.mpvId }
    val current = psc.secondarySid
    val currentIdx = cycle.indexOf(current).let { if (it < 0) 0 else it }
    val step = if (delta == 0) 0 else delta
    val nextIdx = ((currentIdx + step) % cycle.size + cycle.size) % cycle.size
    val nextSid = cycle[nextIdx]
    psc.setSecondarySidOptimistic(nextSid)
    player.secondarySid = nextSid

    val toastValue = if (nextSid == -1) {
        getString(R.string.status_off)
    } else {
        // Friendly track name so the user can see which language they landed on.
        available.firstOrNull { it.mpvId == nextSid }?.name ?: "#$nextSid"
    }
    showToast(getString(R.string.btn_secondary_sub), toastValue)
    return currentSecondarySubState()
}

internal fun MPVActivity.swapPrimaryAndSecondarySub() {
    val primary = psc.sid
    val secondary = psc.secondarySid
    if (secondary == -1) return
    // Clear secondary first — mpv auto-rejects the same track in both slots.
    psc.setSecondarySidOptimistic(-1)
    player.secondarySid = -1
    selectTrackForFile("sub", secondary)
    saveSeriesTrackPick("sub", secondary)
    if (primary != -1) {
        psc.setSecondarySidOptimistic(primary)
        player.secondarySid = primary
    }
    showToast(
        getString(R.string.btn_secondary_sub),
        getString(R.string.status_swapped)
    )
}

internal fun MPVActivity.applySavedSubFilterDefaults() {
    if (!subtitleState.persistSubFilters) return
    mpvSetOptionString("sub-scale", SUB_SCALE_STEPS[subtitleState.subScaleLevel].toString())
    mpvSetOptionString("sub-pos", SUB_POSITION_STEPS[subtitleState.subPosLevel].toString())
    mpvSetOptionString("secondary-sub-pos", SUB_POSITION_STEPS[subtitleState.secondaryPosLevel].toString())
    if (isSubWidthOn()) {
        snapshotSubStyleBaselineIfNeeded()
        mpvSetPropertyInt("sub-margin-x", subWidthMarginX(SUB_WIDTH_STEPS[subtitleState.subWidthLevel]))
    }
}
