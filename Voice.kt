package com.screenrec

import kotlin.math.abs
import kotlin.math.max

// cleans the recorder's own voice: rumble cut, noise gate, clarity boost
class Voice(rate: Int) {
    private val hpA = (1.0 / (1.0 + 2 * Math.PI * 100 / rate)).toFloat()
    private val lpK = (2 * Math.PI * 1800 / (2 * Math.PI * 1800 + rate)).toFloat()
    private var lastIn = 0f
    private var hp = 0f
    private var low = 0f
    private var envelope = 0f
    private var gate = 1f

    fun process(sample: Float, denoise: Boolean, clarity: Boolean): Float {
        var x = sample
        hp = hpA * (hp + x - lastIn)
        lastIn = x
        if (denoise) x = hp
        envelope = max(abs(x), envelope * 0.9995f)
        val target = if (denoise && envelope < 500f) 0.2f else 1f
        gate += (target - gate) * 0.002f
        x *= gate
        low += lpK * (x - low)
        if (clarity) x += 0.6f * (x - low)
        return x
    }

    companion object {
        // soft limiter so loud voices do not crackle
        fun limit(x: Float): Short {
            val knee = 26000f
            val room = 32767f - knee
            val a = abs(x)
            val y = if (a <= knee) a else knee + room * ((a - knee) / (a - knee + room))
            return (if (x < 0) -y else y).toInt().toShort()
        }
    }
}
