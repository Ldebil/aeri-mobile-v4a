package com.llsl.viper4android.effect

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

sealed class EffectPref<T>(
    val effectKey: String,
    val paramId: Int,
    val jsonKey: String,
    val defaultValue: T,
    val get: (EffectState) -> T,
    val set: EffectState.(T) -> EffectState,
    prefKeyOverride: String? = null,
) {
    val prefKey: String = prefKeyOverride ?: if (paramId != -1) paramId.toString() else if (effectKey.isEmpty()) jsonKey else "${effectKey}_$jsonKey"
}

class IntPref(effectKey: String, paramId: Int, jsonKey: String, defaultValue: Int,
              get: (EffectState) -> Int, set: EffectState.(Int) -> EffectState,
              val range: IntRange? = null) : EffectPref<Int>(effectKey, paramId, jsonKey, defaultValue, get, set) {
    fun clamp(value: Int): Int = range?.let { value.coerceIn(it) } ?: value
}

class FloatPref(effectKey: String, paramId: Int, jsonKey: String, defaultValue: Float,
                get: (EffectState) -> Float, set: EffectState.(Float) -> EffectState,
                val range: ClosedFloatingPointRange<Float>? = null) : EffectPref<Float>(effectKey, paramId, jsonKey, defaultValue, get, set) {
    fun clamp(value: Float): Float = range?.let { value.coerceIn(it) } ?: value
}

class BoolPref(effectKey: String, paramId: Int, jsonKey: String, defaultValue: Boolean,
               get: (EffectState) -> Boolean, set: EffectState.(Boolean) -> EffectState,
               prefKeyOverride: String? = null) : EffectPref<Boolean>(effectKey, paramId, jsonKey, defaultValue, get, set, prefKeyOverride)

class StringPref(effectKey: String, paramId: Int, jsonKey: String, defaultValue: String,
                 get: (EffectState) -> String, set: EffectState.(String) -> EffectState) : EffectPref<String>(effectKey, paramId, jsonKey, defaultValue, get, set)

class NullableLongPref(effectKey: String, jsonKey: String, get: (EffectState) -> Long?,
                       set: EffectState.(Long?) -> EffectState) : EffectPref<Long?>(effectKey, -1, jsonKey, null, get, set)

sealed class ListPref<E>(effectKey: String, paramId: Int, jsonKey: String, defaultValue: List<E>,
                          get: (EffectState) -> List<E>, set: EffectState.(List<E>) -> EffectState) : EffectPref<List<E>>(effectKey, paramId, jsonKey, defaultValue, get, set) {
    abstract val padValue: E
}

class IntListPref(effectKey: String, paramId: Int, jsonKey: String, defaultValue: List<Int>,
                  get: (EffectState) -> List<Int>, set: EffectState.(List<Int>) -> EffectState,
                  val range: IntRange? = null) : ListPref<Int>(effectKey, paramId, jsonKey, defaultValue, get, set) {
    override val padValue = 0
    fun clampElement(value: Int): Int = range?.let { value.coerceIn(it) } ?: value
}

class FloatListPref(effectKey: String, paramId: Int, jsonKey: String, defaultValue: List<Float>,
                    get: (EffectState) -> List<Float>, set: EffectState.(List<Float>) -> EffectState,
                    val range: ClosedFloatingPointRange<Float>? = null) : ListPref<Float>(effectKey, paramId, jsonKey, defaultValue, get, set) {
    override val padValue = 0.0f
    fun clampElement(value: Float): Float = range?.let { value.coerceIn(it) } ?: value
}

class BoolListPref(effectKey: String, paramId: Int, jsonKey: String, defaultValue: List<Boolean>,
                   get: (EffectState) -> List<Boolean>, set: EffectState.(List<Boolean>) -> EffectState) : ListPref<Boolean>(effectKey, paramId, jsonKey, defaultValue, get, set) {
    override val padValue = true
}

class DoubleListPref(effectKey: String, paramId: Int, jsonKey: String, defaultValue: List<Double>,
                     get: (EffectState) -> List<Double>, set: EffectState.(List<Double>) -> EffectState,
                     val range: ClosedFloatingPointRange<Double>? = null) : ListPref<Double>(effectKey, paramId, jsonKey, defaultValue, get, set) {
    override val padValue = 0.0
    fun clampElement(value: Double): Double = range?.let { value.coerceIn(it) } ?: value
    fun toFloatArray(value: List<Double>): FloatArray = value.map { it.toFloat() }.toFloatArray()
}

val EFFECT_PREFS: List<EffectPref<*>> = listOf(Effects.masterEnable) + EFFECT_GROUPS.flatMap { it.prefs }
val ENABLE_PREF_BY_EFFECT_KEY: Map<String, BoolPref> = EFFECT_GROUPS.mapNotNull { g ->
    (g.prefs.firstOrNull { it.jsonKey == "enable" } as? BoolPref)?.let { g.effectKey to it }
}.toMap()

private const val SCHEMA = 2.1

fun serializeEffectPrefs(state: EffectState): JSONObject {
    val root = JSONObject().put("schemaVersion", SCHEMA).put("masterEnable", state.masterEnable)
    for (group in EFFECT_GROUPS) {
        val obj = JSONObject()
        for (pref in group.prefs) putPref(obj, pref, state)
        root.put(group.effectKey, obj)
    }
    val eqPresets = JSONArray()
    state.eq.presets.forEach { p -> eqPresets.put(JSONObject().put("id", p.id).put("name", p.name).put("nameKey", p.nameKey ?: JSONObject.NULL).put("bandCount", p.bandCount).put("bands", p.bands)) }
    root.put("eqPresets", eqPresets)
    val dsPresets = JSONArray()
    state.dynamicSystem.presets.forEach { p -> dsPresets.put(JSONObject().put("id", p.id).put("name", p.name).put("nameKey", p.nameKey ?: JSONObject.NULL).put("xLow", p.xLow).put("xHigh", p.xHigh).put("yLow", p.yLow).put("yHigh", p.yHigh).put("sideGainLow", p.sideGainLow.toDouble()).put("sideGainHigh", p.sideGainHigh.toDouble())) }
    root.put("dsPresets", dsPresets)
    return root
}

private fun putPref(obj: JSONObject, pref: EffectPref<*>, state: EffectState) {
    when (pref) {
        is IntPref -> obj.put(pref.jsonKey, pref.get(state))
        is FloatPref -> obj.put(pref.jsonKey, pref.get(state).toDouble())
        is BoolPref -> obj.put(pref.jsonKey, pref.get(state))
        is StringPref -> obj.put(pref.jsonKey, pref.get(state))
        is NullableLongPref -> obj.put(pref.jsonKey, pref.get(state) ?: JSONObject.NULL)
        is IntListPref -> obj.put(pref.jsonKey, JSONArray(pref.get(state)))
        is FloatListPref -> obj.put(pref.jsonKey, JSONArray(pref.get(state).map(Float::toDouble)))
        is BoolListPref -> obj.put(pref.jsonKey, JSONArray(pref.get(state)))
        is DoubleListPref -> obj.put(pref.jsonKey, JSONArray(pref.get(state)))
    }
}

fun deserializeEffectPrefs(obj: JSONObject, defaults: EffectState = EffectState()): EffectState {
    var s = defaults.copy(masterEnable = obj.optBoolean("masterEnable", defaults.masterEnable))
    for (group in EFFECT_GROUPS) {
        val src = obj.optJSONObject(group.effectKey) ?: continue
        for (pref in group.prefs) s = readPref(s, pref, src)
    }
    val eq = obj.optJSONArray("eqPresets")
    if (eq != null) {
        val presets = (0 until eq.length()).mapNotNull { i -> eq.optJSONObject(i)?.let { p ->
            com.llsl.viper4android.data.model.EqPreset(p.optLong("id"), p.optString("name"), p.optString("nameKey").takeIf(String::isNotBlank), p.optInt("bandCount", 10), p.optString("bands"))
        } }
        s = s.copy(eq = s.eq.copy(presets = presets))
    }
    val ds = obj.optJSONArray("dsPresets")
    if (ds != null) {
        val presets = (0 until ds.length()).mapNotNull { i -> ds.optJSONObject(i)?.let { p ->
            com.llsl.viper4android.data.model.DsPreset(p.optLong("id"), p.optString("name"), p.optString("nameKey").takeIf(String::isNotBlank), p.optInt("xLow"), p.optInt("xHigh"), p.optInt("yLow"), p.optInt("yHigh"), p.optDouble("sideGainLow").toFloat(), p.optDouble("sideGainHigh").toFloat())
        } }
        s = s.copy(dynamicSystem = s.dynamicSystem.copy(presets = presets))
    }
    return s
}

private fun readPref(state: EffectState, pref: EffectPref<*>, obj: JSONObject): EffectState {
    if (!obj.has(pref.jsonKey)) return state
    return when (pref) {
        is IntPref -> pref.set(state, pref.clamp(obj.optInt(pref.jsonKey, pref.get(state))))
        is FloatPref -> pref.set(state, pref.clamp(obj.optDouble(pref.jsonKey, pref.get(state).toDouble()).toFloat()))
        is BoolPref -> pref.set(state, obj.optBoolean(pref.jsonKey, pref.get(state)))
        is StringPref -> pref.set(state, obj.optString(pref.jsonKey, pref.get(state)))
        is NullableLongPref -> pref.set(state, if (obj.isNull(pref.jsonKey)) null else obj.optLong(pref.jsonKey))
        is IntListPref -> {
            val a = obj.optJSONArray(pref.jsonKey) ?: return state
            pref.set(state, (0 until a.length()).map { pref.clampElement(a.optInt(it)) })
        }
        is FloatListPref -> {
            val a = obj.optJSONArray(pref.jsonKey) ?: return state
            pref.set(state, (0 until a.length()).map { pref.clampElement(a.optDouble(it).toFloat()) })
        }
        is BoolListPref -> {
            val a = obj.optJSONArray(pref.jsonKey) ?: return state
            pref.set(state, (0 until a.length()).map { a.optBoolean(it) })
        }
        is DoubleListPref -> {
            val a = obj.optJSONArray(pref.jsonKey) ?: return state
            pref.set(state, (0 until a.length()).map { pref.clampElement(a.optDouble(it)) })
        }
    }
}
