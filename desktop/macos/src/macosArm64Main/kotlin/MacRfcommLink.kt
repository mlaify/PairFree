@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.omegadestroyer.pairfree.macos

import io.github.omegadestroyer.pairfree.bluetooth.ControlLink
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import platform.IOBluetooth.IOBluetoothDevice
import platform.IOBluetooth.IOBluetoothRFCOMMChannel
import platform.IOBluetooth.IOBluetoothRFCOMMChannelDelegateProtocol
import platform.IOBluetooth.IOBluetoothSDPServiceRecord
import platform.IOBluetooth.IOBluetoothSDPUUID
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * The classic serial channel on macOS: an IOBluetooth RFCOMM channel to the service with [service]'s UUID on the paired earbuds
 * at [address].
 *
 * IOBluetooth delivers a channel's events on the run loop of the thread that opened it, so every IOBluetooth call here runs on
 * the main queue and the program's main thread must run its run loop (`CFRunLoopRun`, or AppKit's). The coroutines that call
 * this link run elsewhere and only wait.
 *
 * It opens nothing but this one channel: the earbuds must already be connected to the Mac (they are, when they play its sound),
 * and closing the link closes the channel, not the connection.
 *
 * Checked against PacketLogger traces of an A3959 (PAIRFREE_MACOS_HANDOFF/A3959_LINUX_CAPTURE.md): macOS negotiates the channel,
 * its modem signals and its credits itself, whichever side opened the connection.
 */
internal class MacRfcommLink(
    private val address: String,
    private val service: String,
    private val log: ((String) -> Unit)?,
) : ControlLink {
    private val inbound = Channel<ByteArray>(Channel.UNLIMITED)
    private val opened = CompletableDeferred<Int>()
    private val writeLock = Mutex()
    private var lastWrite: TimeMark? = null

    // Touched on the main queue only, but for `closed`.
    private var channel: IOBluetoothRFCOMMChannel? = null
    private var delegate: Delegate? = null

    @Volatile
    private var closed = false

    private var sent = 0L

    @Volatile
    private var received = 0L

    override val traffic: String get() = "$sent bytes sent, $received received"

    override suspend fun connect() {
        val device = onMain {
            IOBluetoothDevice.deviceWithAddressString(address.replace(':', '-'))
                ?: throw IOException("not a Bluetooth address: $address")
        }
        if (!onMain { device.isConnected() }) throw IOException("the earbuds are not connected to this Mac")

        val channelId = channelId(device)
        log?.invoke("service $service is on RFCOMM channel $channelId")

        val status = onMain {
            if (closed) throw IOException("link was closed while resolving its service")
            val events = Delegate(this)
            delegate = events
            memScoped {
                val out = alloc<ObjCObjectVar<IOBluetoothRFCOMMChannel?>>()
                val started = device.openRFCOMMChannelAsync(out.ptr, withChannelID = channelId, delegate = events)
                channel = out.value
                started
            }
        }
        if (status != SUCCESS) {
            close()
            throw IOException("could not start opening RFCOMM channel $channelId (IOReturn ${hex(status)})")
        }
        val result = withTimeoutOrNull(OPEN_TIMEOUT_MS) { opened.await() }
        if (result != SUCCESS) {
            close()
            throw IOException(
                if (result == null) "RFCOMM channel $channelId did not open in ${OPEN_TIMEOUT_MS / 1000} s"
                else "could not open RFCOMM channel $channelId (IOReturn ${hex(result)})",
            )
        }
    }

    /**
     * The service's RFCOMM channel from the records macOS holds for the device. macOS reads them all when the earbuds connect;
     * where the record is not there yet, one query is started and its answer waited for.
     */
    private suspend fun channelId(device: IOBluetoothDevice): UByte {
        val uuid = sdpUuid(service)
        var asked = false
        var waited = 0L
        while (true) {
            val found = onMain {
                val record: IOBluetoothSDPServiceRecord? = device.getServiceRecordForUUID(uuid)
                record?.let {
                    memScoped {
                        val id = alloc<UByteVar>()
                        if (it.getRFCOMMChannelID(id.ptr) == SUCCESS) id.value else null
                    }
                }
            }
            if (found != null) return found
            if (!asked) {
                asked = true
                log?.invoke("service record not held by macOS yet, asking the earbuds")
                val status = onMain { device.performSDPQuery(null) }
                if (status != SUCCESS) throw IOException("could not ask the earbuds for their services (IOReturn ${hex(status)})")
            }
            if (waited >= SDP_TIMEOUT_MS) throw IOException("the earbuds do not offer service $service")
            delay(SDP_POLL_MS)
            waited += SDP_POLL_MS
        }
    }

    override suspend fun send(frame: ByteArray): Unit = writeLock.withLock {
        val wait = lastWrite?.let { WRITE_GAP_MS - it.elapsedNow().inWholeMilliseconds } ?: 0
        if (wait > 0) delay(wait)
        onMain {
            val open = channel?.takeIf { !closed } ?: throw IOException("not connected")
            // writeSync takes no more than the channel's frame size at a time.
            val most = open.getMTU().toInt().takeIf { it > 0 } ?: frame.size
            var offset = 0
            frame.usePinned { pinned ->
                while (offset < frame.size) {
                    val count = minOf(most, frame.size - offset)
                    val status = open.writeSync(pinned.addressOf(offset), count.convert())
                    if (status != SUCCESS) throw IOException("RFCOMM write failed (IOReturn ${hex(status)})")
                    offset += count
                }
            }
        }
        sent += frame.size
        lastWrite = TimeSource.Monotonic.markNow()
        log?.invoke("send " + hex(frame))
    }

    override fun reads(): Flow<ByteArray> = flow {
        for (bytes in inbound) emit(bytes)
        throw IOException("RFCOMM channel closed")
    }

    override fun close() {
        if (closed) return
        closed = true
        opened.complete(CLOSED)
        inbound.close(IOException("RFCOMM channel closed"))
        dispatch_async(dispatch_get_main_queue()) {
            channel?.let {
                it.setDelegate(null)
                it.closeChannel()
            }
            channel = null
            delegate = null
        }
    }

    private fun openComplete(status: Int) {
        opened.complete(status)
    }

    private fun data(bytes: ByteArray) {
        received += bytes.size
        inbound.trySend(bytes)
    }

    private fun closedByEarbuds() {
        if (closed) return
        closed = true
        opened.complete(CLOSED)
        inbound.close(IOException("RFCOMM channel closed by the earbuds"))
    }

    /** IOBluetooth's events for the channel; they arrive on the main thread. */
    private class Delegate(private val link: MacRfcommLink) : NSObject(), IOBluetoothRFCOMMChannelDelegateProtocol {
        override fun rfcommChannelOpenComplete(rfcommChannel: IOBluetoothRFCOMMChannel?, status: Int) {
            link.openComplete(status)
        }

        override fun rfcommChannelData(rfcommChannel: IOBluetoothRFCOMMChannel?, data: COpaquePointer?, length: ULong) {
            if (data == null || length == 0uL) return
            link.data(data.reinterpret<kotlinx.cinterop.ByteVar>().readBytes(length.toInt()))
        }

        override fun rfcommChannelClosed(rfcommChannel: IOBluetoothRFCOMMChannel?) {
            link.closedByEarbuds()
        }
    }

    private companion object {
        const val SUCCESS = 0
        const val CLOSED = -1
        const val OPEN_TIMEOUT_MS = 10_000L
        const val SDP_TIMEOUT_MS = 8_000L
        const val SDP_POLL_MS = 250L

        /** The gap the Linux link keeps between writes too. */
        const val WRITE_GAP_MS = 50L
    }
}

/** Runs [block] on the main queue, where IOBluetooth is used, and returns what it gives or throws. */
internal suspend fun <T> onMain(block: () -> T): T = suspendCancellableCoroutine { continuation ->
    dispatch_async(dispatch_get_main_queue()) {
        try {
            continuation.resume(block())
        } catch (failure: Throwable) {
            continuation.resumeWithException(failure)
        }
    }
}

/** A 128-bit service UUID ("0cf12d31-fac3-4553-bd80-d6832e7b3959") as IOBluetooth's SDP searches take it. */
private fun sdpUuid(uuid: String): IOBluetoothSDPUUID {
    val digits = uuid.replace("-", "")
    if (digits.length != 32) throw IOException("not a service UUID: $uuid")
    val bytes = ByteArray(16) { digits.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    return bytes.usePinned { IOBluetoothSDPUUID.uuidWithBytes(it.addressOf(0), 16.convert()) }
        ?: throw IOException("not a service UUID: $uuid")
}

internal fun hex(bytes: ByteArray): String = bytes.joinToString(" ") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

private fun hex(status: Int): String = "0x" + status.toUInt().toString(16)
