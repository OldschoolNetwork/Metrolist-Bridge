package com.metrolist.shared.ui.player

import androidx.compose.runtime.mutableStateOf

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

object StageStatus {
    // Only phone views use this clock. The encoded presentation reads the original player.
    val phonePosition = MutableStateFlow(0L)
    fun display(source: StateFlow<Long>): StateFlow<Long> = if (active.value) phonePosition else source

    val active = mutableStateOf(false)
    val available = mutableStateOf(false)
}
