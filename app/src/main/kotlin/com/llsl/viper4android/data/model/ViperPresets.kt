package com.llsl.viper4android.data.model

data class EqPreset(
    val id: Long = 0,
    val name: String,
    val nameKey: String? = null,
    val bandCount: Int,
    val bands: String,
)

data class DsPreset(
    val id: Long = 0,
    val name: String,
    val nameKey: String? = null,
    val xLow: Int,
    val xHigh: Int,
    val yLow: Int,
    val yHigh: Int,
    val sideGainLow: Float,
    val sideGainHigh: Float,
)
