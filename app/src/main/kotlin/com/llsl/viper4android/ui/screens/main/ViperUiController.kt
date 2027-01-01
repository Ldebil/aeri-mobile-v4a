package com.llsl.viper4android.ui.screens.main

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import com.llsl.viper4android.data.model.DsPreset
import com.llsl.viper4android.data.model.EqPreset
import com.llsl.viper4android.effect.*
import com.llsl.viper4android.viper.ViperParams
import com.llsl.viper4android.utils.WavDecoder
import io.github.grapedjuice.ytmrs.player.ViPERControl

/**
 * A small in-process replacement for ViPER's original service-backed MainViewModel.
 * It keeps the original EffectSections UI API while routing changes directly to Aeri's JNI DSP.
 */
class ViperUiController private constructor(context: Context) {
    companion object {
        @Volatile private var shared: ViperUiController? = null

        /** Creates the process-wide controller once, including when playback starts without the UI. */
        fun initialize(context: Context): ViperUiController = shared ?: synchronized(this) {
            shared ?: ViperUiController(context.applicationContext).also { shared = it }
        }
    }

    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences("aeri_viper_effects", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(readStoredState())
    val state: StateFlow<EffectState> = _state.asStateFlow()

    private val io = Executors.newSingleThreadExecutor { task ->
        Thread(task, "Aeri-ViPER-files").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())
    private val _kernelFileList = MutableStateFlow(scanFiles("Kernel", keepExtension = true))
    private val _vdcFileList = MutableStateFlow(scanFiles("DDC", keepExtension = false))
    val kernelFileList: StateFlow<List<String>> = _kernelFileList.asStateFlow()
    val vdcFileList: StateFlow<List<String>> = _vdcFileList.asStateFlow()

    init {
        ViPERControl.enabled = _state.value.masterEnable
        dispatchAll(_state.value)
        // Rehydrate file-backed DSP assets without blocking the UI or touching the audio thread.
        val selectedKernel = _state.value.convolver.kernelFile
        val selectedDdc = _state.value.ddc.device
        io.execute {
            loadKernelFromDisk(selectedKernel)
            loadDdcFromDisk(selectedDdc)
        }
    }


    private fun effectDirectory(name: String): File = File(appContext.filesDir, name).apply { mkdirs() }

    private fun scanFiles(directory: String, keepExtension: Boolean): List<String> =
        effectDirectory(directory).listFiles()?.filter { it.isFile }?.map { file ->
            if (keepExtension) file.name else file.nameWithoutExtension
        }?.sortedBy { it.lowercase() }.orEmpty()

    private fun refreshFileLists() {
        _kernelFileList.value = scanFiles("Kernel", keepExtension = true)
        _vdcFileList.value = scanFiles("DDC", keepExtension = false)
    }

    private fun displayName(uri: Uri): String {
        val cursor = appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        cursor?.use { if (it.moveToFirst()) it.getString(0)?.takeIf(String::isNotBlank)?.let { name -> return name } }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf(String::isNotBlank) ?: "imported"
    }

    private fun safeBaseName(name: String): String =
        name.substringBeforeLast('.', name).replace(Regex("[^A-Za-z0-9._ -]"), "_")
            .trim().trim('.').take(64).ifBlank { "imported" }

    private fun uniqueFile(directory: File, base: String, extension: String): File {
        var candidate = File(directory, "$base.$extension")
        var suffix = 2
        while (candidate.exists()) {
            candidate = File(directory, "${base}_$suffix.$extension")
            suffix++
        }
        return candidate
    }

    private fun readLimited(uri: Uri, maxBytes: Int = 64 * 1024 * 1024): ByteArray {
        val input = appContext.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Unable to open selected file")
        input.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                require(output.size() + count <= maxBytes) { "File is larger than ${maxBytes / (1024 * 1024)} MB" }
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        }
    }

    private fun readStoredState(): EffectState {
        val raw = preferences.getString("effect_state", null)
        val stored = raw?.let {
            runCatching { deserializeEffectPrefs(JSONObject(it)) }.getOrElse { EffectState() }
        } ?: EffectState()
        return stored.withBuiltinDynamicSystemPresets()
    }

    /** Add the upstream Dynamic System device profiles while preserving user-created presets. */
    private fun EffectState.withBuiltinDynamicSystemPresets(): EffectState {
        val builtins = BuiltinPresets.BUILTIN_DS_PRESETS.mapIndexed { index, preset ->
            DsPreset(
                id = -(index + 1L),
                name = preset.key,
                nameKey = preset.key,
                xLow = preset.xLow,
                xHigh = preset.xHigh,
                yLow = preset.yLow,
                yHigh = preset.yHigh,
                sideGainLow = preset.sideGainLow,
                sideGainHigh = preset.sideGainHigh,
            )
        }
        val builtinKeys = builtins.mapNotNull { it.nameKey }.toSet()
        val selectedPresetKey = dynamicSystem.presets
            .firstOrNull { it.id == dynamicSystem.presetId }
            ?.nameKey
        val customPresets = dynamicSystem.presets.filterNot { preset ->
            preset.nameKey?.let(builtinKeys::contains) == true
        }
        val selectedPresetId = selectedPresetKey?.let { key ->
            builtins.firstOrNull { it.nameKey == key }?.id
        } ?: dynamicSystem.presetId

        return copy(
            dynamicSystem = dynamicSystem.copy(
                presetId = selectedPresetId,
                presets = builtins + customPresets,
            ),
        )
    }

    private fun commit(next: EffectState) {
        _state.value = next
        runCatching {
            preferences.edit().putString("effect_state", serializeEffectPrefs(next).toString()).apply()
        }
        ViPERControl.enabled = next.masterEnable
    }

    private fun <T> clamp(pref: EffectPref<T>, value: T): T {
        @Suppress("UNCHECKED_CAST")
        return when (pref) {
            is IntPref -> pref.clamp(value as Int) as T
            is FloatPref -> pref.clamp(value as Float) as T
            is DoubleListPref -> (value as List<Double>).map(pref::clampElement) as T
            is FloatListPref -> (value as List<Float>).map(pref::clampElement) as T
            is IntListPref -> (value as List<Int>).map(pref::clampElement) as T
            else -> value
        }
    }

    fun <T> applyPref(pref: EffectPref<T>, value: T) {
        val normalized = clamp(pref, value)
        val next = pref.set(_state.value, normalized)
        commit(next)
        if (pref === Effects.masterEnable) {
            ViPERControl.enabled = next.masterEnable
        } else {
            dispatchPref(pref, normalized)
        }
    }

    fun <T> applyBandPref(pref: ListPref<T>, index: Int, value: T, bandCount: Int = index + 1) {
        if (index < 0) return
        val old = _state.value
        val values = pref.get(old).toMutableList()
        val required = maxOf(index + 1, bandCount)
        while (values.size < required) values += pref.padValue
        values[index] = value
        val normalized = clamp(pref, values)
        commit(pref.set(old, normalized))
        dispatchListElement(pref, index, normalized[index])
    }

    private fun dispatchAll(state: EffectState) {
        ViPERControl.enabled = state.masterEnable
        for (pref in EFFECT_PREFS) dispatchPref(pref as EffectPref<Any?>, pref.get(state))
    }

    private fun <T> dispatchPref(pref: EffectPref<T>, value: T) {
        if (pref.paramId <= 0) return
        when (pref) {
            is BoolPref -> ViPERControl.setBool(pref.paramId, value as Boolean)
            is IntPref -> ViPERControl.setInt(pref.paramId, value as Int)
            is FloatPref -> ViPERControl.setFloat(pref.paramId, value as Float)
            is IntListPref -> (value as List<Int>).forEachIndexed { i, v -> dispatchListElement(pref, i, v) }
            is FloatListPref -> (value as List<Float>).forEachIndexed { i, v -> dispatchListElement(pref, i, v) }
            is BoolListPref -> (value as List<Boolean>).forEachIndexed { i, v -> dispatchListElement(pref, i, v) }
            is DoubleListPref -> (value as List<Double>).forEachIndexed { i, v ->
                // The DSP's array setter and indexed scalar setter are both supported. Using the
                // indexed form avoids allocating/copying an array on the real-time audio thread.
                ViPERControl.setFloat(ViperParams.PARAM_EQUALIZER_BAND_LEVEL, v.toFloat(), i)
            }
            else -> Unit // File-backed values are handled by the dedicated import path.
        }
    }

    private fun dispatchListElement(pref: ListPref<*>, index: Int, value: Any?) {
        if (pref.paramId <= 0) return
        when (value) {
            is Boolean -> ViPERControl.setBool(pref.paramId, value, index)
            is Int -> ViPERControl.setInt(pref.paramId, value, index)
            is Float -> ViPERControl.setFloat(pref.paramId, value, index)
            is Double -> ViPERControl.setFloat(pref.paramId, value.toFloat(), index)
        }
    }

    fun setMasterEnabled(value: Boolean) = applyPref(Effects.masterEnable, value)

    fun setEqEnabled(value: Boolean) = applyPref(Effects.equalizer.enable, value)
    fun setEqBandCount(value: Int) {
        val count = value.coerceIn(10, 31)
        applyPref(Effects.equalizer.bandCount, count)
        val current = _state.value.eq.bands
        val resized = List(count) { current.getOrElse(it) { 0.0 } }
        applyPref(Effects.equalizer.bands, resized)
    }
    fun setEqBands(value: List<Double>) = applyPref(Effects.equalizer.bands, value)
    fun resetEqBands() = setEqBands(List(_state.value.eq.bandCount) { 0.0 })
    fun setEqPreset(id: Long) {
        val preset = _state.value.eq.presets.firstOrNull { it.id == id } ?: return
        val bands = preset.bands.split(';').mapNotNull { it.trim().toDoubleOrNull() }
        if (bands.isEmpty()) return
        if (preset.bandCount != _state.value.eq.bandCount) setEqBandCount(preset.bandCount)
        applyPref(Effects.equalizer.presetId, id)
        setEqBands(List(_state.value.eq.bandCount) { bands.getOrElse(it) { 0.0 } })
    }
    fun addEqPreset(name: String) {
        val clean = name.trim().take(48)
        if (clean.isEmpty()) return
        val eq = _state.value.eq
        val preset = EqPreset(System.currentTimeMillis(), clean, null, eq.bandCount, eq.bands.joinToString(";") { String.format(java.util.Locale.US, "%.2f", it) })
        commit(_state.value.copy(eq = eq.copy(presetId = preset.id, presets = eq.presets + preset)))
    }
    fun deleteEqPreset(id: Long) {
        val eq = _state.value.eq
        commit(_state.value.copy(eq = eq.copy(presetId = eq.presetId.takeUnless { it == id }, presets = eq.presets.filterNot { it.id == id })))
    }

    fun setDynamicEqEnabled(value: Boolean) = applyPref(Effects.dynamicEq.enable, value)
    fun addDynamicEqBand() {
        val s = _state.value.dynamicEq
        if (s.bandCount >= 10) return
        val nextIndex = s.bandCount
        applyPref(Effects.dynamicEq.bandCount, nextIndex + 1)
        applyBandPref(Effects.dynamicEq.freqs, nextIndex, (s.freqs.lastOrNull() ?: 400).let { (it * 2).coerceAtMost(18000) })
        applyBandPref(Effects.dynamicEq.qs, nextIndex, 1.0f)
        applyBandPref(Effects.dynamicEq.gains, nextIndex, 0.0f)
        applyBandPref(Effects.dynamicEq.thresholds, nextIndex, -20.0f)
        applyBandPref(Effects.dynamicEq.attacks, nextIndex, 10.0f)
        applyBandPref(Effects.dynamicEq.releases, nextIndex, 100.0f)
        applyBandPref(Effects.dynamicEq.filterTypes, nextIndex, 0)
    }
    fun removeDynamicEqBand(index: Int) {
        val s = _state.value.dynamicEq
        if (s.bandCount <= 1 || index !in 0 until s.bandCount) return
        fun <T> drop(pref: ListPref<T>) {
            val list = pref.get(_state.value).toMutableList()
            if (index < list.size) list.removeAt(index)
            applyPref(pref, list)
        }
        drop(Effects.dynamicEq.freqs)
        drop(Effects.dynamicEq.qs)
        drop(Effects.dynamicEq.gains)
        drop(Effects.dynamicEq.thresholds)
        drop(Effects.dynamicEq.attacks)
        drop(Effects.dynamicEq.releases)
        drop(Effects.dynamicEq.filterTypes)
        applyPref(Effects.dynamicEq.bandCount, s.bandCount - 1)
    }

    fun setConvolverEnabled(value: Boolean) = applyPref(Effects.convolver.enable, value)

    fun setConvolverKernel(value: String) {
        applyPref(Effects.convolver.kernelFile, value)
        io.execute { loadKernelFromDisk(value) }
    }

    fun deleteKernelFile(name: String) {
        io.execute {
            File(effectDirectory("Kernel"), name).delete()
            if (_state.value.convolver.kernelFile == name) {
                main.post { setConvolverKernel("") }
            }
            refreshFileLists()
        }
    }

    fun setDdcEnabled(value: Boolean) = applyPref(Effects.ddc.enable, value)

    fun setDdcDevice(value: String) {
        applyPref(Effects.ddc.device, value)
        io.execute { loadDdcFromDisk(value) }
    }

    fun deleteVdcFile(name: String) {
        io.execute {
            File(effectDirectory("DDC"), "$name.vdc").delete()
            if (_state.value.ddc.device == name) {
                main.post { setDdcDevice("") }
            }
            refreshFileLists()
        }
    }

    fun importKernels(uris: List<Uri>, onComplete: (Int) -> Unit) {
        io.execute {
            var imported = 0
            for (uri in uris) {
                runCatching {
                    val original = displayName(uri)
                    val extension = original.substringAfterLast('.', "wav").lowercase()
                    require(extension in setOf("wav", "irs")) { "Choose a WAV or IRS impulse response" }
                    val bytes = readLimited(uri)
                    val decoded = WavDecoder.decode(bytes)
                    require(decoded.frameCount >= 16 && decoded.channels in 1..2) { "Invalid impulse response" }
                    require(decoded.samples.size <= 12_000_000) { "Impulse response exceeds the DSP size limit" }
                    require(decoded.samples.all(Float::isFinite)) { "Impulse response contains non-finite samples" }
                    val file = uniqueFile(effectDirectory("Kernel"), safeBaseName(original), "wav")
                    file.writeBytes(bytes)
                    imported++
                }
            }
            refreshFileLists()
            main.post { onComplete(imported) }
        }
    }

    fun importVdcs(uris: List<Uri>, onComplete: (Int) -> Unit) {
        io.execute {
            var imported = 0
            for (uri in uris) {
                runCatching {
                    val original = displayName(uri)
                    val extension = original.substringAfterLast('.', "vdc").lowercase()
                    require(extension == "vdc") { "Choose a VDC coefficient file" }
                    val bytes = readLimited(uri, maxBytes = 4 * 1024 * 1024)
                    parseVdc(bytes)
                    val file = uniqueFile(effectDirectory("DDC"), safeBaseName(original), "vdc")
                    file.writeBytes(bytes)
                    imported++
                }
            }
            refreshFileLists()
            main.post { onComplete(imported) }
        }
    }

    private fun loadKernelFromDisk(name: String) {
        if (name.isBlank()) {
            ViPERControl.unloadConvolverKernel()
            return
        }
        runCatching {
            val file = File(effectDirectory("Kernel"), name)
            require(file.isFile) { "Impulse response not found: $name" }
            val decoded = WavDecoder.decode(file.readBytes())
            ViPERControl.loadConvolverKernel(decoded.samples, decoded.frameCount, decoded.channels, name.hashCode())
        }
    }

    private fun parseVdc(bytes: ByteArray): Pair<FloatArray, Int> {
        val lines = bytes.toString(Charsets.UTF_8).lineSequence()
        var at44100: FloatArray? = null
        var at48000: FloatArray? = null
        for (line in lines) {
            val trimmed = line.trim()
            when {
                trimmed.startsWith("SR_44100:") -> at44100 = trimmed.removePrefix("SR_44100:").split(',').map { it.trim().toFloat() }.toFloatArray()
                trimmed.startsWith("SR_48000:") -> at48000 = trimmed.removePrefix("SR_48000:").split(',').map { it.trim().toFloat() }.toFloatArray()
            }
        }
        val a = at44100 ?: throw IllegalArgumentException("VDC has no SR_44100 coefficients")
        val b = at48000 ?: throw IllegalArgumentException("VDC has no SR_48000 coefficients")
        require(a.isNotEmpty() && a.size == b.size && a.size % 5 == 0 && a.size / 5 <= 8192) { "Invalid VDC coefficient count" }
        require(a.all(Float::isFinite) && b.all(Float::isFinite)) { "VDC contains invalid coefficients" }
        val coefficients = FloatArray(a.size + b.size)
        a.copyInto(coefficients, 0)
        b.copyInto(coefficients, a.size)
        return coefficients to (a.size / 5)
    }

    private fun loadDdcFromDisk(name: String) {
        if (name.isBlank()) {
            ViPERControl.loadDdcCoefficients(FloatArray(0), 0)
            return
        }
        runCatching {
            val file = File(effectDirectory("DDC"), "$name.vdc")
            require(file.isFile) { "DDC file not found: $name" }
            val (coefficients, sections) = parseVdc(file.readBytes())
            ViPERControl.loadDdcCoefficients(coefficients, sections)
        }
    }

    fun setPlaybackGainControlEnabled(v: Boolean) = applyPref(Effects.playbackGainControl.enable, v)
    fun setLufsEnabled(v: Boolean) = applyPref(Effects.lufs.enable, v)
    fun setFetCompressorEnabled(v: Boolean) = applyPref(Effects.fetCompressor.enable, v)
    fun setMultibandCompressorEnabled(v: Boolean) = applyPref(Effects.multibandCompressor.enable, v)
    fun setSpectrumExtensionEnabled(v: Boolean) = applyPref(Effects.spectrumExtension.enable, v)
    fun setFieldSurroundEnabled(v: Boolean) = applyPref(Effects.fieldSurround.enable, v)
    fun setDiffSurroundEnabled(v: Boolean) = applyPref(Effects.diffSurround.enable, v)
    fun setStereoImagerEnabled(v: Boolean) = applyPref(Effects.stereoImager.enable, v)
    fun setHeadphoneSurroundEnabled(v: Boolean) = applyPref(Effects.headphoneSurround.enable, v)
    fun setReverbEnabled(v: Boolean) = applyPref(Effects.reverb.enable, v)
    fun setDynamicSystemEnabled(v: Boolean) = applyPref(Effects.dynamicSystem.enable, v)
    fun setTubeSimulatorEnabled(v: Boolean) = applyPref(Effects.tubeSimulator.enable, v)
    fun setPsychoacousticBassEnabled(v: Boolean) = applyPref(Effects.psychoacousticBass.enable, v)
    fun setBassEnabled(v: Boolean) = applyPref(Effects.bass.enable, v)
    fun setBassMonoEnabled(v: Boolean) = applyPref(Effects.bassMono.enable, v)
    fun setClarityEnabled(v: Boolean) = applyPref(Effects.clarity.enable, v)
    fun setCureEnabled(v: Boolean) = applyPref(Effects.cure.enable, v)
    fun setAnalogXEnabled(v: Boolean) = applyPref(Effects.analogX.enable, v)
    fun setSpeakerCorrectionEnabled(v: Boolean) = applyPref(Effects.speakerCorrection.enable, v)

    fun setDynamicSystemXLow(v: Int) = applyPref(Effects.dynamicSystem.xLow, v)
    fun setDynamicSystemXHigh(v: Int) = applyPref(Effects.dynamicSystem.xHigh, v)
    fun setDynamicSystemYLow(v: Int) = applyPref(Effects.dynamicSystem.yLow, v)
    fun setDynamicSystemYHigh(v: Int) = applyPref(Effects.dynamicSystem.yHigh, v)
    fun setDynamicSystemSideGainLow(v: Float) = applyPref(Effects.dynamicSystem.sideGainLow, v)
    fun setDynamicSystemSideGainHigh(v: Float) = applyPref(Effects.dynamicSystem.sideGainHigh, v)
    fun resetDynamicSystemCoefficients() {
        applyPref(Effects.dynamicSystem.xLow, 0)
        applyPref(Effects.dynamicSystem.xHigh, 0)
        applyPref(Effects.dynamicSystem.yLow, 0)
        applyPref(Effects.dynamicSystem.yHigh, 0)
        applyPref(Effects.dynamicSystem.sideGainLow, 0.5f)
        applyPref(Effects.dynamicSystem.sideGainHigh, 0.5f)
    }
    fun setDynamicSystemPreset(id: Long) {
        val preset = _state.value.dynamicSystem.presets.firstOrNull { it.id == id } ?: return
        applyPref(Effects.dynamicSystem.presetId, id)
        applyPref(Effects.dynamicSystem.xLow, preset.xLow)
        applyPref(Effects.dynamicSystem.xHigh, preset.xHigh)
        applyPref(Effects.dynamicSystem.yLow, preset.yLow)
        applyPref(Effects.dynamicSystem.yHigh, preset.yHigh)
        applyPref(Effects.dynamicSystem.sideGainLow, preset.sideGainLow)
        applyPref(Effects.dynamicSystem.sideGainHigh, preset.sideGainHigh)
    }
    fun addDynamicSystemPreset(name: String) {
        val clean = name.trim().take(48)
        if (clean.isEmpty()) return
        val s = _state.value.dynamicSystem
        val preset = DsPreset(System.currentTimeMillis(), clean, null, s.xLow, s.xHigh, s.yLow, s.yHigh, s.sideGainLow, s.sideGainHigh)
        commit(_state.value.copy(dynamicSystem = s.copy(presetId = preset.id, presets = s.presets + preset)))
    }
    fun deleteDynamicSystemPreset(id: Long) {
        val s = _state.value.dynamicSystem
        commit(_state.value.copy(dynamicSystem = s.copy(presetId = s.presetId.takeUnless { it == id }, presets = s.presets.filterNot { it.id == id })))
    }
}
