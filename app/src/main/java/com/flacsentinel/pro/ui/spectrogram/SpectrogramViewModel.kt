package com.flacsentinel.pro.ui.spectrogram

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.flacsentinel.pro.core.di.SentinelContainer
import com.flacsentinel.pro.core.model.ColormapType
import com.flacsentinel.pro.core.model.SpectrogramHandle
import com.flacsentinel.pro.core.model.TrackUiModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.roundToInt

enum class SpectrogramCompareMode(val label: String) {
    SINGLE("Single"),
    SIDE_BY_SIDE("Side-by-Side"),
    WIPE("Wipe A/B")
}

enum class ZoomAxisMode(val label: String) {
    SMART_XY("Auto X/Y"),
    COUPLED("Coupled"),
    TIME_X("Time X"),
    FREQ_Y("Freq Y")
}

@Immutable
data class SpectrogramSlotRender(
    val track: TrackUiModel? = null,
    val imageBitmap: ImageBitmap? = null,
    val widthBins: Int = 0,
    val heightBins: Int = 0,
    val sampleRate: Int = 0,
    val nyquistHz: Float = 22050f,
    val durationMs: Long = 0L,
    val isLoading: Boolean = false,
    val error: String? = null
)

@Immutable
data class CrosshairReadout(
    val normX: Float,
    val normYFromBottom: Float,
    val timeMsA: Long,
    val timeMsB: Long?,
    val freqHz: Float,
    val dbFsA: Float?,
    val dbFsB: Float?
)

@Immutable
data class SpectrogramUiState(
    val slotA: SpectrogramSlotRender = SpectrogramSlotRender(),
    val slotB: SpectrogramSlotRender = SpectrogramSlotRender(),
    val compareMode: SpectrogramCompareMode = SpectrogramCompareMode.SINGLE,
    val activeSingleIsB: Boolean = false,
    val colormap: ColormapType = ColormapType.SOX,
    val dbFloor: Float = -120f,
    val zoomAxisMode: ZoomAxisMode = ZoomAxisMode.SMART_XY,
    val highResolution: Boolean = false,
    val showCutoffGuides: Boolean = true
)

/**
 * 256-entry scientific colormap lookup tables for zero-allocation bitmap rendering.
 */
object SpectrogramColormaps {
    private val soxLut = buildLut(
        arrayOf(
            0.00f to intArrayOf(5, 5, 7),
            0.18f to intArrayOf(28, 12, 78),
            0.40f to intArrayOf(148, 22, 118),
            0.64f to intArrayOf(238, 86, 32),
            0.85f to intArrayOf(255, 222, 74),
            1.00f to intArrayOf(255, 255, 255)
        )
    )

    private val infernoLut = buildLut(
        arrayOf(
            0.00f to intArrayOf(0, 0, 4),
            0.14f to intArrayOf(27, 12, 65),
            0.29f to intArrayOf(74, 12, 107),
            0.43f to intArrayOf(120, 28, 109),
            0.57f to intArrayOf(165, 44, 96),
            0.71f to intArrayOf(207, 68, 70),
            0.84f to intArrayOf(237, 105, 37),
            0.93f to intArrayOf(247, 209, 61),
            1.00f to intArrayOf(252, 255, 164)
        )
    )

    private val viridisLut = buildLut(
        arrayOf(
            0.00f to intArrayOf(68, 1, 84),
            0.17f to intArrayOf(72, 40, 120),
            0.33f to intArrayOf(62, 73, 137),
            0.50f to intArrayOf(49, 104, 142),
            0.64f to intArrayOf(31, 158, 137),
            0.78f to intArrayOf(53, 183, 121),
            0.90f to intArrayOf(181, 222, 43),
            1.00f to intArrayOf(253, 231, 37)
        )
    )

    private val monochromeLut = buildLut(
        arrayOf(
            0.00f to intArrayOf(5, 5, 7),
            0.25f to intArrayOf(26, 31, 40),
            0.55f to intArrayOf(92, 104, 122),
            0.82f to intArrayOf(184, 214, 232),
            1.00f to intArrayOf(245, 251, 255)
        )
    )

    fun getLut(type: ColormapType): IntArray = when (type) {
        ColormapType.SOX -> soxLut
        ColormapType.INFERNO -> infernoLut
        ColormapType.VIRIDIS -> viridisLut
        ColormapType.MONOCHROME -> monochromeLut
    }

    private fun buildLut(stops: Array<Pair<Float, IntArray>>): IntArray {
        val lut = IntArray(256)
        for (i in 0 until 256) {
            val t = i / 255f
            var s0 = stops.first()
            var s1 = stops.last()
            for (k in 0 until stops.lastIndex) {
                if (t >= stops[k].first && t <= stops[k + 1].first) {
                    s0 = stops[k]
                    s1 = stops[k + 1]
                    break
                }
            }
            val span = (s1.first - s0.first).coerceAtLeast(1e-5f)
            val f = ((t - s0.first) / span).coerceIn(0f, 1f)
            val r = (s0.second[0] + (s1.second[0] - s0.second[0]) * f).roundToInt().coerceIn(0, 255)
            val g = (s0.second[1] + (s1.second[1] - s0.second[1]) * f).roundToInt().coerceIn(0, 255)
            val b = (s0.second[2] + (s1.second[2] - s0.second[2]) * f).roundToInt().coerceIn(0, 255)
            lut[i] = Color.argb(255, r, g, b)
        }
        return lut
    }
}

/**
 * Reusable double-buffered Bitmap & pixel staging pool per spectrogram slot.
 * Zero per-frame allocations during 120 Hz Canvas renders.
 */
private class ReusableSlotBitmapPool {
    private var bitmap0: Bitmap? = null
    private var bitmap1: Bitmap? = null
    private var useBuffer1 = false
    private var pixels: IntArray = IntArray(0)
    private var scratchFloats: FloatArray = FloatArray(0)

    fun render(
        handle: SpectrogramHandle,
        colormap: ColormapType,
        dbFloor: Float,
        dbCeil: Float = 0f
    ): ImageBitmap? {
        if (handle.isClosed || handle.widthBins <= 0 || handle.heightBins <= 0) return null
        val w = handle.widthBins
        val h = handle.heightBins
        val total = w * h

        if (pixels.size != total) {
            pixels = IntArray(total)
            scratchFloats = FloatArray(total)
        }

        val targetBitmap = acquireBitmap(w, h)
        val fb: FloatBuffer = handle.buffer.duplicate().apply {
            order(ByteOrder.nativeOrder())
            clear()
        }.asFloatBuffer()

        val available = fb.remaining().coerceAtMost(total)
        if (available == total) {
            fb.get(scratchFloats, 0, total)
        } else {
            for (i in 0 until total) {
                scratchFloats[i] = if (i < available) fb.get(i) else dbFloor
            }
        }

        val lut = SpectrogramColormaps.getLut(colormap)
        val invRange = 255f / (dbCeil - dbFloor).coerceAtLeast(1f)

        // Handle stores [timeBin * heightBins + freqBin], where freqBin=0 is 0 Hz (bottom)
        // and Bitmap row y=0 is top (Nyquist).
        for (y in 0 until h) {
            val freqBin = (h - 1) - y
            val rowOffset = y * w
            for (x in 0 until w) {
                val db = scratchFloats[x * h + freqBin]
                val lutIndex = ((db - dbFloor) * invRange).toInt().coerceIn(0, 255)
                pixels[rowOffset + x] = lut[lutIndex]
            }
        }

        targetBitmap.setPixels(pixels, 0, w, 0, 0, w, h)
        targetBitmap.prepareToDraw()
        return targetBitmap.asImageBitmap()
    }

    private fun acquireBitmap(width: Int, height: Int): Bitmap {
        useBuffer1 = !useBuffer1
        val existing = if (useBuffer1) bitmap1 else bitmap0
        if (existing != null && !existing.isRecycled && existing.width == width && existing.height == height) {
            return existing
        }
        existing?.recycle()
        val created = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        if (useBuffer1) {
            bitmap1 = created
        } else {
            bitmap0 = created
        }
        return created
    }

    fun release() {
        bitmap0?.recycle()
        bitmap0 = null
        bitmap1?.recycle()
        bitmap1 = null
        pixels = IntArray(0)
        scratchFloats = FloatArray(0)
    }
}

class SpectrogramViewModel(
    private val container: SentinelContainer
) : ViewModel() {

    private val libraryRepository = container.libraryRepository

    private val _uiState = MutableStateFlow(SpectrogramUiState())
    val uiState: StateFlow<SpectrogramUiState> = _uiState.asStateFlow()

    val availableTracks = libraryRepository.observeTracks(
        query = "",
        filter = com.flacsentinel.pro.core.model.TrackFilter.ALL
    ).stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList()
    )

    private var handleA: SpectrogramHandle? = null
    private var handleB: SpectrogramHandle? = null
    private var floatViewA: FloatBuffer? = null
    private var floatViewB: FloatBuffer? = null

    private val poolA = ReusableSlotBitmapPool()
    private val poolB = ReusableSlotBitmapPool()

    private var jobA: Job? = null
    private var jobB: Job? = null

    fun loadTrackA(track: TrackUiModel, switchToSingleA: Boolean = true) {
        if (switchToSingleA && _uiState.value.slotB.track == null) {
            _uiState.update { it.copy(compareMode = SpectrogramCompareMode.SINGLE, activeSingleIsB = false) }
        }
        loadSlot(track = track, isSlotB = false)
    }

    fun loadTrackB(track: TrackUiModel, switchToAbIfBothReady: Boolean = true) {
        loadSlot(track = track, isSlotB = true)
        if (switchToAbIfBothReady && _uiState.value.slotA.track != null) {
            _uiState.update {
                if (it.compareMode == SpectrogramCompareMode.SINGLE) {
                    it.copy(compareMode = SpectrogramCompareMode.WIPE)
                } else {
                    it
                }
            }
        }
    }

    fun loadAbPair(trackA: TrackUiModel?, trackB: TrackUiModel?) {
        if (trackA != null && trackA.id != _uiState.value.slotA.track?.id) {
            loadSlot(trackA, isSlotB = false)
        }
        if (trackB != null && trackB.id != _uiState.value.slotB.track?.id) {
            loadSlot(trackB, isSlotB = true)
        }
        if (trackA != null && trackB != null) {
            _uiState.update {
                it.copy(
                    compareMode = if (it.compareMode == SpectrogramCompareMode.SINGLE) {
                        SpectrogramCompareMode.WIPE
                    } else {
                        it.compareMode
                    }
                )
            }
        }
    }

    private fun loadSlot(track: TrackUiModel, isSlotB: Boolean) {
        if (isSlotB) jobB?.cancel() else jobA?.cancel()
        val job = viewModelScope.launch {
            _uiState.update { state ->
                if (isSlotB) {
                    state.copy(slotB = state.slotB.copy(track = track, isLoading = true, error = null))
                } else {
                    state.copy(slotA = state.slotA.copy(track = track, isLoading = true, error = null))
                }
            }

            val hiRes = _uiState.value.highResolution
            val tBins = if (hiRes) 1024 else 512
            val fBins = if (hiRes) 512 else 256

            val newHandle = withContext(Dispatchers.IO) {
                runCatching {
                    libraryRepository.loadSpectrogram(track = track, timeBins = tBins, freqBins = fBins)
                }.getOrNull()
            }

            if (newHandle == null) {
                _uiState.update { state ->
                    val errSlot = SpectrogramSlotRender(
                        track = track,
                        isLoading = false,
                        error = "Unable to decode spectrogram buffer"
                    )
                    if (isSlotB) state.copy(slotB = errSlot) else state.copy(slotA = errSlot)
                }
                return@launch
            }

            if (isSlotB) {
                handleB?.close()
                handleB = newHandle
                floatViewB = newHandle.buffer.duplicate().apply {
                    order(ByteOrder.nativeOrder())
                    clear()
                }.asFloatBuffer()
            } else {
                handleA?.close()
                handleA = newHandle
                floatViewA = newHandle.buffer.duplicate().apply {
                    order(ByteOrder.nativeOrder())
                    clear()
                }.asFloatBuffer()
            }

            reRenderSlot(isSlotB = isSlotB, track = track, handle = newHandle)
        }
        if (isSlotB) jobB = job else jobA = job
    }

    private suspend fun reRenderSlot(
        isSlotB: Boolean,
        track: TrackUiModel,
        handle: SpectrogramHandle
    ) {
        val stateSnapshot = _uiState.value
        val bitmap = withContext(Dispatchers.Default) {
            val pool = if (isSlotB) poolB else poolA
            pool.render(
                handle = handle,
                colormap = stateSnapshot.colormap,
                dbFloor = stateSnapshot.dbFloor
            )
        }

        _uiState.update { state ->
            val updated = SpectrogramSlotRender(
                track = track,
                imageBitmap = bitmap,
                widthBins = handle.widthBins,
                heightBins = handle.heightBins,
                sampleRate = handle.sampleRate,
                nyquistHz = handle.nyquistHz,
                durationMs = handle.durationMs.takeIf { it > 0L } ?: track.durationMs,
                isLoading = false,
                error = if (bitmap == null) "Render buffer invalid" else null
            )
            if (isSlotB) state.copy(slotB = updated) else state.copy(slotA = updated)
        }
    }

    fun setColormap(colormap: ColormapType) {
        if (_uiState.value.colormap == colormap) return
        _uiState.update { it.copy(colormap = colormap) }
        reRenderLoadedSlots()
    }

    fun setDbFloor(floor: Float) {
        val clamped = floor.coerceIn(-120f, -60f)
        if (_uiState.value.dbFloor == clamped) return
        _uiState.update { it.copy(dbFloor = clamped) }
        reRenderLoadedSlots()
    }

    fun setCompareMode(mode: SpectrogramCompareMode) {
        _uiState.update { it.copy(compareMode = mode) }
    }

    fun setActiveSingleSlot(isB: Boolean) {
        _uiState.update { it.copy(activeSingleIsB = isB) }
    }

    fun setZoomAxisMode(mode: ZoomAxisMode) {
        _uiState.update { it.copy(zoomAxisMode = mode) }
    }

    fun toggleCutoffGuides() {
        _uiState.update { it.copy(showCutoffGuides = !it.showCutoffGuides) }
    }

    fun toggleHighResolution() {
        _uiState.update { it.copy(highResolution = !it.highResolution) }
        _uiState.value.slotA.track?.let { loadSlot(it, isSlotB = false) }
        _uiState.value.slotB.track?.let { loadSlot(it, isSlotB = true) }
    }

    private fun reRenderLoadedSlots() {
        val trackA = _uiState.value.slotA.track
        val hA = handleA
        if (trackA != null && hA != null && !hA.isClosed) {
            viewModelScope.launch { reRenderSlot(false, trackA, hA) }
        }
        val trackB = _uiState.value.slotB.track
        val hB = handleB
        if (trackB != null && hB != null && !hB.isClosed) {
            viewModelScope.launch { reRenderSlot(true, trackB, hB) }
        }
    }

    /**
     * Zero-allocation crosshair inspector reading exact dBFS directly from C++ DirectByteBuffer.
     */
    fun sampleCrosshair(
        normX: Float,
        normYFromBottom: Float,
        displayNyquistHz: Float
    ): CrosshairReadout {
        val clampedX = normX.coerceIn(0f, 1f)
        val clampedY = normYFromBottom.coerceIn(0f, 1f)
        val targetFreqHz = clampedY * displayNyquistHz

        val hA = handleA
        val fvA = floatViewA
        val dbA = if (hA != null && fvA != null && !hA.isClosed) {
            sampleHandleDb(hA, fvA, clampedX, targetFreqHz)
        } else {
            null
        }

        val hB = handleB
        val fvB = floatViewB
        val dbB = if (hB != null && fvB != null && !hB.isClosed) {
            sampleHandleDb(hB, fvB, clampedX, targetFreqHz)
        } else {
            null
        }

        val durA = (hA?.durationMs?.takeIf { it > 0L } ?: _uiState.value.slotA.durationMs)
        val durB = (hB?.durationMs?.takeIf { it > 0L } ?: _uiState.value.slotB.durationMs)

        return CrosshairReadout(
            normX = clampedX,
            normYFromBottom = clampedY,
            timeMsA = (clampedX * durA).toLong(),
            timeMsB = if (hB != null) (clampedX * durB).toLong() else null,
            freqHz = targetFreqHz,
            dbFsA = dbA,
            dbFsB = dbB
        )
    }

    private fun sampleHandleDb(
        handle: SpectrogramHandle,
        floatView: FloatBuffer,
        normX: Float,
        freqHz: Float
    ): Float? {
        if (handle.nyquistHz <= 0f || handle.widthBins <= 0 || handle.heightBins <= 0) return null
        if (freqHz > handle.nyquistHz) return null
        val tBin = (normX * (handle.widthBins - 1)).roundToInt().coerceIn(0, handle.widthBins - 1)
        val fNorm = (freqHz / handle.nyquistHz).coerceIn(0f, 1f)
        val fBin = (fNorm * (handle.heightBins - 1)).roundToInt().coerceIn(0, handle.heightBins - 1)
        val idx = tBin * handle.heightBins + fBin
        return if (idx in 0 until floatView.limit()) floatView.get(idx) else null
    }

    override fun onCleared() {
        super.onCleared()
        jobA?.cancel()
        jobB?.cancel()
        handleA?.close()
        handleB?.close()
        handleA = null
        handleB = null
        floatViewA = null
        floatViewB = null
        poolA.release()
        poolB.release()
    }

    class Factory(private val container: SentinelContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SpectrogramViewModel(container) as T
        }
    }
}
