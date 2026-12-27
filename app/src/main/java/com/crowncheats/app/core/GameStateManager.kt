package com.crowncheats.app.core

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class OverlayKind { TEXT, OBJECT, AD_CONTROL, TARGET }

data class Overlay(val box: Box, val label: String, val kind: OverlayKind)

data class UiState(
    val running: Boolean = false,
    val paused: Boolean = false,
    val status: String = "Idle",
    val screen: ScreenState? = null,
    val objective: String = "Waiting to start",
    val confidence: Float = 0f,
    val adStatus: String = "No ad",
    val preview: Bitmap? = null,
    val frameW: Int = 1,
    val frameH: Int = 1,
    val overlays: List<Overlay> = emptyList(),
    val variables: Map<String, String> = emptyMap(),
    val learnedStates: Int = 0,
    val teaching: Boolean = false,
)

/** Single observable source of truth for what the AI currently sees and intends. */
class GameStateManager {
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    fun update(transform: (UiState) -> UiState) {
        _state.value = transform(_state.value)
    }

    fun reset() {
        _state.value = UiState()
    }
}
