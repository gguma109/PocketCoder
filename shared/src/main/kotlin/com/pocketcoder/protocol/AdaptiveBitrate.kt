package com.pocketcoder.protocol

/**
 * Chooses the video bitrate limit from how late packets arrive. The sender stamps every packet; the smallest
 * (arrival - stamp) seen on a connection is the uncongested delay, so anything above it is queueing on the link.
 * Clocks of the two devices are never compared directly. All times are microseconds.
 */
class AdaptiveBitrate(cap: Int = 40) {
    var cap = cap
        private set
    @Volatile var current = cap
        private set
    @Volatile var lagMs = 0L
        private set
    private var startedAt = -1L
    private var baseline = Long.MAX_VALUE
    private var lateSince = -1L
    private var cleanSince = -1L
    private var lastUp = -1L
    private var upWait = UP_WAIT
    private var windowStart = -1L
    private var windowBytes = 0L
    private var rate = 0.0
    private var peakRate = 0.0

    @Synchronized fun limit(value: Int) {
        if (value == cap) return
        cap = value; current = value; upWait = UP_WAIT; lastUp = -1
    }
    /** Call once per new video connection. */
    @Synchronized fun begin() {
        startedAt = -1; baseline = Long.MAX_VALUE; lateSince = -1; cleanSince = -1
        windowStart = -1; windowBytes = 0; rate = 0.0; peakRate = 0.0; lagMs = 0
    }
    /** Returns true when [current] changed and the video should be requested again. */
    @Synchronized fun packet(arrivalUs: Long, sentUs: Long, bytes: Int): Boolean {
        if (startedAt < 0) { startedAt = arrivalUs; cleanSince = arrivalUs; windowStart = arrivalUs }
        baseline = minOf(baseline, arrivalUs - sentUs)
        val lag = arrivalUs - sentUs - baseline
        lagMs = lag / 1000
        windowBytes += bytes
        if (arrivalUs - windowStart >= WINDOW) {
            rate = windowBytes * 8.0 / (arrivalUs - windowStart)
            peakRate = maxOf(peakRate, rate)
            windowStart = arrivalUs; windowBytes = 0
        }
        // The server may replay the current picture group first; do not mistake that burst for congestion.
        if (arrivalUs - startedAt < GRACE) { cleanSince = arrivalUs; return false }
        if (lag > LATE) {
            cleanSince = arrivalUs
            if (lateSince < 0) lateSince = arrivalUs
            // A single radio hiccup drains quickly. Only a queue that stays is a link that is too slow.
            return arrivalUs - lateSince >= LATE_FOR && lower(arrivalUs, rate * .8)
        }
        lateSince = -1
        if (lag > CLEAN) { cleanSince = arrivalUs; return false }
        val next = LEVELS.lastOrNull { it in (current + 1)..cap } ?: cap
        // A still desktop needs almost no data, which says nothing about whether the link could carry more.
        if (current < cap && arrivalUs - cleanSince >= upWait && peakRate >= current * .4) {
            current = next; lastUp = arrivalUs
            return true
        }
        return false
    }
    /** The connection died instead of slowing down. */
    @Synchronized fun failed(nowUs: Long) { if (startedAt >= 0) lower(nowUs, current - 1.0) }

    private fun lower(now: Long, target: Double): Boolean {
        val next = LEVELS.firstOrNull { it < current && it <= target } ?: LEVELS.last()
        if (next >= current) return false
        // Going up did not hold: wait longer before the next try, so the picture does not restart again and again.
        upWait = if (lastUp >= 0 && now - lastUp < RETRY) minOf(upWait * 2, MAX_UP_WAIT) else UP_WAIT
        current = next
        return true
    }
    companion object {
        val LEVELS = listOf(80, 60, 40, 25, 15, 10, 6, 3)
        private const val GRACE = 2_000_000L
        private const val WINDOW = 500_000L
        private const val LATE = 350_000L
        private const val LATE_FOR = 600_000L
        private const val CLEAN = 120_000L
        private const val UP_WAIT = 20_000_000L
        private const val RETRY = 40_000_000L
        private const val MAX_UP_WAIT = 300_000_000L
    }
}
