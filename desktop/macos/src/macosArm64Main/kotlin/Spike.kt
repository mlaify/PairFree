@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlinx.coroutines.DelicateCoroutinesApi::class,
    kotlinx.coroutines.ExperimentalCoroutinesApi::class,
)

package io.github.omegadestroyer.pairfree.macos

import io.github.omegadestroyer.pairfree.bluetooth.EarbudsConnection
import io.github.omegadestroyer.pairfree.bluetooth.LinkStatus
import io.github.omegadestroyer.pairfree.protocol.soundcore.SoundcoreCommand
import io.github.omegadestroyer.pairfree.protocol.soundcore.SoundcorePacket
import io.github.omegadestroyer.pairfree.protocol.soundcore.SoundcoreParser
import kotlin.system.exitProcess
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import platform.CoreFoundation.CFRunLoopRun

/** The Soundcore P30i / R50i NC (A3959) control service; other Soundcore models end in their own four digits. */
private const val DEFAULT_SERVICE = "0cf12d31-fac3-4553-bd80-d6832e7b3959"

/** How long the spike listens after its one request. */
private const val LISTEN_MS = 5_000L

/** How long --connect lets the shared connection run before it prints what it learned. */
private const val CONNECTED_MS = 8_000L

/**
 * The macOS spike, three ways:
 *
 * - `PairFreeMacSpike --list` prints the paired earbuds PairFree knows, as [MacTransport] finds them.
 * - `PairFreeMacSpike --connect A4:C1:39:xx:xx:xx` connects to those earbuds through the shared [EarbudsConnection], the same one
 *   the Android, Windows and Linux apps run, over [MacTransport], and prints what the brand's code makes of them for a few seconds.
 * - `PairFreeMacSpike A4:C1:39:xx:xx:xx [service-uuid]` opens the Soundcore control channel through [MacRfcommLink] alone and
 *   sends the one "state" request (`08 ee 00 00 00 01 01 0a 00 02`).
 *
 * All three only read. Nothing here writes a setting, plays a sound or changes the Bluetooth connection.
 */
fun main(args: Array<String>) {
    val first = args.firstOrNull()
    if (first == null || (first == "--connect" && args.size < 2)) {
        println("usage: PairFreeMacSpike --list | --connect <bluetooth-address> | <bluetooth-address> [service-uuid]")
        exitProcess(2)
    }

    // One thread for the conversation (EarbudsConnection is not thread safe); the main thread runs the run loop IOBluetooth
    // delivers its events on.
    val scope = CoroutineScope(newSingleThreadContext("pairfree") + SupervisorJob())
    scope.launch {
        val code = try {
            when (first) {
                "--list" -> list()
                "--connect" -> connect(this, args[1])
                else -> stateRead(this, first, args.getOrNull(1) ?: DEFAULT_SERVICE)
            }
        } catch (failure: Throwable) {
            println("FAILED: ${failure.message ?: failure}")
            1
        }
        exitProcess(code)
    }
    CFRunLoopRun()
}

private suspend fun list(): Int {
    val records = onMain { pairedRecords() }
    println("${records.size} paired device(s) known to macOS:")
    for (record in records) {
        val paired = record.toPaired()
        val what = paired?.let { "${it.brand}, model ${it.model ?: "?"}, service ${it.service ?: "standard serial port"}" } ?: "not earbuds PairFree knows"
        println("  ${record.address}  ${record.name}  (${record.uuids.size} services): $what")
    }
    return 0
}

private suspend fun connect(scope: CoroutineScope, address: String): Int {
    val wanted = address.replace('-', ':').uppercase()
    val transport = MacTransport()
    val device = transport.devices().firstOrNull { it.address == wanted }
    if (device == null) {
        println("No paired earbuds PairFree knows at $wanted; try --list.")
        return 1
    }
    println("connecting to ${device.name} (${device.brand}, model ${device.model ?: "?"})")
    val connection = EarbudsConnection(scope, transport, MacTransport.platform, log = { println("  $it") })
    var connected = false
    val watching = scope.launch {
        connection.status.collect { status ->
            when (status) {
                is LinkStatus.Connected -> {
                    connected = true
                    println("status: connected")
                }
                is LinkStatus.Failed -> {
                    println("status: not connected: ${status.reason.name.lowercase().replace('_', ' ')}")
                    status.attempt?.steps?.forEach { println("  step: $it") }
                }
                else -> println("status: ${status::class.simpleName?.lowercase()}")
            }
        }
    }
    connection.connect(device)
    delay(CONNECTED_MS)

    val state = connection.state.value
    println("state: ${state.values.size} value(s)")
    state.values.forEach { (command, value) -> println("  $command = $value") }
    val groups = connection.settings.value
    println("settings: ${groups.size} group(s)")
    groups.forEach { group -> println("  ${group.tab} / ${group.key}: ${group.settings.joinToString { it.key }}") }

    connection.disconnect()
    delay(300)
    watching.cancel()
    println(if (connected) "OK: the shared connection ran on macOS." else "NOT CONNECTED.")
    return if (connected) 0 else 1
}

private suspend fun stateRead(scope: CoroutineScope, address: String, service: String): Int {
    val start = TimeSource.Monotonic.markNow()
    fun stamp(): String = (start.elapsedNow().inWholeMilliseconds / 1000.0).toString().padEnd(6, '0').take(6)
    val link = MacRfcommLink(address, service) { println("${stamp()}  $it") }

    println("${stamp()}  opening the control channel of $address")
    link.connect()
    println("${stamp()}  channel open")

    val parser = SoundcoreParser()
    var packets = 0
    val reader = scope.launch {
        try {
            link.reads().collect { bytes ->
                println("${stamp()}  recv ${hex(bytes)}")
                parser.feed(bytes).forEach {
                    packets++
                    println("${stamp()}  packet $it")
                }
            }
        } catch (closed: Throwable) {
            println("${stamp()}  ${closed.message}")
        }
    }

    link.send(SoundcorePacket.build(SoundcoreCommand.STATE))
    delay(LISTEN_MS)
    link.close()
    reader.join()

    println("${stamp()}  ${link.traffic}; $packets packet(s) understood, ${parser.rejected} rejected")
    println(if (packets > 0) "OK: the earbuds answered." else "NO ANSWER: the channel opened and the request went out, but nothing came back.")
    return if (packets > 0) 0 else 1
}
