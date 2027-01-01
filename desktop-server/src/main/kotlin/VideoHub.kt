import com.pocketcoder.protocol.*
import java.awt.Rectangle
import java.io.Closeable
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal data class HubPacket(val bytes: ByteArray, val timeUs: Long)

/** One encoder per active profile. Viewers share immutable packets, never an unbounded queue. */
internal class VideoHub(private val encoder: VideoEncoder) : Closeable {
    internal data class Key(val bounds: Rectangle, val profile: VideoProfile)
    private val groups = mutableMapOf<Key, Group>()
    @Synchronized fun subscribe(area: Rectangle, profile: VideoProfile, live: Boolean = false): Subscription {
        val normalized = profile.copy(fps = minOf(encoder.fps, profile.fps))
        val key = Key(Rectangle(area), normalized)
        val group = groups[key] ?: run {
            require(groups.size < 4) { "Too many active video profiles" }
            Group(key, encoder.forProfile(normalized)).also { groups[key] = it; it.start() }
        }
        return group.add(replay = !live)
    }
    @Synchronized fun viewers(): Int = groups.values.sumOf { it.count() }
    @Synchronized fun reset() { groups.values.toList().forEach { it.stop() }; groups.clear() }
    override fun close() = reset()
    internal inner class Subscription(private val group: Group, val header: VideoHeader, private val keepAlive: ByteArray? = null) : Closeable {
        private val queue = ArrayBlockingQueue<HubPacket>(400)
        private val bytes = AtomicInteger()
        @Volatile private var closed = false
        private var started = false
        @Volatile var skipped = 0L
            private set
        @Synchronized fun offer(packet: HubPacket, keyframe: Boolean) {
            if (closed) return
            if (!started && !keyframe) return
            // A viewer on a slow link must not watch the past. Drop what it has not received and resume at the next
            // keyframe instead of ending the stream, which made the viewer reconnect.
            val oldest = queue.peek()
            if (oldest != null && packet.timeUs - oldest.timeUs > MAX_QUEUE_US || bytes.get() + packet.bytes.size > 8_388_608 || queue.remainingCapacity() == 0) {
                while (true) { val stale = queue.poll() ?: break; bytes.addAndGet(-stale.bytes.size); skipped++ }
                started = false
                if (!keyframe) { skipped++; return }
            }
            started = true
            queue.offer(packet)
            bytes.addAndGet(packet.bytes.size)
        }
        fun next(): HubPacket? {
            while (!closed) {
                val packet = queue.poll(1, TimeUnit.SECONDS) ?: if (keepAlive != null) return HubPacket(keepAlive, System.nanoTime() / 1000) else continue
                bytes.addAndGet(-packet.bytes.size); return packet
            }
            return null
        }
        fun end() { closed = true; queue.clear(); bytes.set(0) }
        override fun close() { end(); group.remove(this) }
    }
    companion object { const val MAX_QUEUE_US = 700_000L; private val STILL_ALIVE = byteArrayOf(0, 0, 0, 1, 9, 16) }
    internal inner class Group(private val key: Key, private val selected: VideoEncoder) {
        private val subscribers = mutableListOf<Subscription>()
        private val gop = mutableListOf<HubPacket>()
        private var gopBytes = 0
        private var process: Process? = null
        @Volatile private var stopped = false
        fun start() {
            process = selected.start(key.bounds)
            Thread({
                try {
                    val reader = AccessUnitReader(process!!.inputStream.buffered(65536), selected.videoCodec)
                    while (!stopped) {
                        val bytes = reader.next() ?: break
                        val keyframe = selected.videoCodec.isKeyframe(bytes)
                        val packet = HubPacket(bytes, System.nanoTime() / 1000)
                        synchronized(this) {
                            if (keyframe) { gop.clear(); gopBytes = 0 }
                            if (keyframe || gop.isNotEmpty()) {
                                gop += packet; gopBytes += bytes.size
                                if (gop.size > 400 || gopBytes > 8_388_608) { gop.clear(); gopBytes = 0 }
                            }
                            subscribers.toList().forEach { it.offer(packet, keyframe) }
                        }
                    }
                } catch (_: Exception) { }
                finally { synchronized(this) { subscribers.forEach { it.end() }; gop.clear() }; process?.destroyForcibly(); synchronized(this@VideoHub) { groups.remove(key, this) } }
            }, "pocketcoder-video-hub").apply { isDaemon = true; start() }
        }
        @Synchronized fun add(replay: Boolean): Subscription {
            // Windows Graphics Capture sends nothing while the desktop is still. An empty delimiter unit tells the PC
            // viewer that the stream is alive; without it the viewer timed out and reconnected every few seconds.
            val subscription = Subscription(this, selected.dimensions(key.bounds), if (key.profile.drawCursor) null else STILL_ALIVE)
            val now = System.nanoTime() / 1000
            val still = gop.isNotEmpty() && now - gop.last().timeUs > 200_000
            // A still desktop has no upcoming keyframe to wait for, so even live viewers need the cached picture.
            if (still) gop.forEachIndexed { index, packet -> subscription.offer(packet.copy(timeUs = now), index == 0) }
            else if (replay) gop.forEachIndexed { index, packet -> subscription.offer(packet, index == 0) }
            subscribers += subscription
            return subscription
        }
        @Synchronized fun count() = subscribers.size
        fun remove(subscription: Subscription) {
            synchronized(this@VideoHub) {
                synchronized(this) { subscribers.remove(subscription) }
                if (count() == 0) { stop(); groups.remove(key, this) }
            }
        }
        @Synchronized fun stop() { stopped = true; subscribers.forEach { it.end() }; process?.destroyForcibly() }
    }
}
