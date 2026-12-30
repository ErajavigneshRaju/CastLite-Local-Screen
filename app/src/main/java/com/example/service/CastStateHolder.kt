package com.example.service

import com.example.model.CastStatus
import com.example.model.FpsPreset
import com.example.model.MirrorState
import com.example.model.QualityPreset
import com.example.model.ResolutionPreset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Shared in-process state container keeping ScreenCastService and Jetpack Compose UI
 * synchronized across rotations, backgrounding, and notification actions.
 */
object CastStateHolder {
    private val _state = MutableStateFlow(MirrorState())
    val state: StateFlow<MirrorState> = _state.asStateFlow()

    fun update(transform: (MirrorState) -> MirrorState) {
        _state.update(transform)
    }

    fun setStatus(status: CastStatus) {
        _state.update { it.copy(status = status) }
    }

    fun setSettings(
        resolution: ResolutionPreset? = null,
        fpsCap: FpsPreset? = null,
        jpegQuality: QualityPreset? = null,
        requirePin: Boolean? = null,
        accessPin: String? = null
    ) {
        _state.update { current ->
            current.copy(
                resolution = resolution ?: current.resolution,
                fpsCap = fpsCap ?: current.fpsCap,
                jpegQuality = jpegQuality ?: current.jpegQuality,
                requirePin = requirePin ?: current.requirePin,
                accessPin = accessPin ?: current.accessPin
            )
        }
    }

    fun updateNetwork(localIp: String?) {
        _state.update { it.copy(localIp = localIp) }
    }

    fun resetToStopped(localIp: String?) {
        _state.update { current ->
            current.copy(
                status = CastStatus.Stopped,
                localIp = localIp ?: current.localIp,
                viewerCount = 0,
                currentFps = 0,
                lastFrameBytes = 0,
                usedFallbackPort = false
            )
        }
    }
}
