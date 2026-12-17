@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.omegadestroyer.pairfree.macos

import kotlinx.cinterop.CVariable
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.value
import platform.AudioToolbox.kAudioHardwareServiceDeviceProperty_VirtualMainVolume
import platform.CoreAudio.AudioObjectGetPropertyData
import platform.CoreAudio.AudioObjectGetPropertyDataSize
import platform.CoreAudio.AudioObjectHasProperty
import platform.CoreAudio.AudioObjectID
import platform.CoreAudio.AudioObjectIsPropertySettable
import platform.CoreAudio.AudioObjectPropertyAddress
import platform.CoreAudio.AudioObjectSetPropertyData
import platform.CoreAudio.kAudioDevicePropertyDeviceIsRunningSomewhere
import platform.CoreAudio.kAudioDevicePropertyMute
import platform.CoreAudio.kAudioDevicePropertyScopeOutput
import platform.CoreAudio.kAudioHardwarePropertyDefaultOutputDevice
import platform.CoreAudio.kAudioObjectPropertyScopeGlobal
import platform.CoreAudio.kAudioObjectSystemObject
import platform.CoreAudio.kAudioObjectUnknown
import platform.darwin.UInt32Var
import platform.posix.getpid

/**
 * The volume of the Mac's default sound output, through CoreAudio: the tests turn it to the top and put it back, as on Windows and
 * Linux. CoreAudio's calls may come from any thread.
 */
internal object MacSystemVolume {
    private class Saved(val device: AudioObjectID, val volume: Float, val muted: Boolean?)

    /** The output a test turned up, as it was before. */
    private var saved: Saved? = null

    /** True when the default output has a volume that can be set (a display's or a digital output's may have none). */
    val canSet: Boolean
        get() {
            val device = defaultOutput() ?: return false
            return settable(device, VOLUME, kAudioDevicePropertyScopeOutput) && readFloat(device, VOLUME) != null
        }

    fun begin() {
        if (saved != null) return
        val device = defaultOutput() ?: return
        val volume = readFloat(device, VOLUME) ?: return
        val muted = readUInt(device, kAudioDevicePropertyMute, kAudioDevicePropertyScopeOutput)?.let { it != 0u }
        saved = Saved(device, volume, muted)
        if (muted == true) writeUInt(device, kAudioDevicePropertyMute, 0u)
        writeFloat(device, VOLUME, 1f)
    }

    fun end() {
        val before = saved ?: return
        saved = null
        writeFloat(before.device, VOLUME, before.volume)
        if (before.muted == true) writeUInt(before.device, kAudioDevicePropertyMute, 1u)
    }

    /**
     * True while another program plays sound. macOS 14.2 and later say which programs send sound out, so PairFree's own tone is
     * left out; before that only whether the output is in use at all, which is true during PairFree's own tone too.
     */
    fun musicActive(): Boolean {
        othersPlaying()?.let { return it }
        val device = defaultOutput() ?: return false
        return readUInt(device, kAudioDevicePropertyDeviceIsRunningSomewhere, kAudioObjectPropertyScopeGlobal)?.let { it != 0u } == true
    }

    /** Whether a program other than this one sends sound out, or null where macOS does not list them. */
    private fun othersPlaying(): Boolean? = memScoped {
        val list = address(PROCESS_LIST, kAudioObjectPropertyScopeGlobal)
        if (!AudioObjectHasProperty(kAudioObjectSystemObject.convert(), list.ptr)) return null
        val size = alloc<UInt32Var>()
        if (AudioObjectGetPropertyDataSize(kAudioObjectSystemObject.convert(), list.ptr, 0u, null, size.ptr) != 0) return null
        val count = size.value.toInt() / sizeOf<UIntVar>().toInt()
        if (count == 0) return false
        val ids = allocArray<UIntVar>(count)
        if (AudioObjectGetPropertyData(kAudioObjectSystemObject.convert(), list.ptr, 0u, null, size.ptr, ids) != 0) return null
        val mine = getpid()
        (0 until size.value.toInt() / sizeOf<UIntVar>().toInt()).any { i ->
            val process = ids[i]
            readUInt(process, PROCESS_RUNNING_OUTPUT, kAudioObjectPropertyScopeGlobal)?.let { it != 0u } == true &&
                readInt(process, PROCESS_PID) != mine
        }
    }

    private fun defaultOutput(): AudioObjectID? =
        readUInt(kAudioObjectSystemObject.convert(), kAudioHardwarePropertyDefaultOutputDevice, kAudioObjectPropertyScopeGlobal)
            ?.takeIf { it != kAudioObjectUnknown }

    private fun kotlinx.cinterop.NativePlacement.address(selector: UInt, scope: UInt): AudioObjectPropertyAddress =
        alloc<AudioObjectPropertyAddress>().apply {
            mSelector = selector
            mScope = scope
            mElement = 0u // the main element
        }

    private fun settable(id: AudioObjectID, selector: UInt, scope: UInt): Boolean = memScoped {
        val at = address(selector, scope)
        val can = alloc<kotlinx.cinterop.BooleanVar>()
        AudioObjectHasProperty(id, at.ptr) && AudioObjectIsPropertySettable(id, at.ptr, can.ptr) == 0 && can.value
    }

    private inline fun <reified T : CVariable, R> read(id: AudioObjectID, selector: UInt, scope: UInt, value: (T) -> R): R? = memScoped {
        val at = address(selector, scope)
        if (!AudioObjectHasProperty(id, at.ptr)) return null
        val out = alloc<T>()
        val size = alloc<UInt32Var>().apply { this.value = sizeOf<T>().convert() }
        if (AudioObjectGetPropertyData(id, at.ptr, 0u, null, size.ptr, out.ptr) != 0) return null
        value(out)
    }

    private fun readUInt(id: AudioObjectID, selector: UInt, scope: UInt): UInt? = read<UIntVar, UInt>(id, selector, scope) { it.value }

    private fun readInt(id: AudioObjectID, selector: UInt): Int? = read<IntVar, Int>(id, selector, kAudioObjectPropertyScopeGlobal) { it.value }

    private fun readFloat(id: AudioObjectID, selector: UInt): Float? =
        read<FloatVar, Float>(id, selector, kAudioDevicePropertyScopeOutput) { it.value }

    private fun writeFloat(id: AudioObjectID, selector: UInt, v: Float) = memScoped {
        val at = address(selector, kAudioDevicePropertyScopeOutput)
        val data = alloc<FloatVar>().apply { value = v }
        AudioObjectSetPropertyData(id, at.ptr, 0u, null, sizeOf<FloatVar>().convert(), data.ptr)
        Unit
    }

    private fun writeUInt(id: AudioObjectID, selector: UInt, v: UInt) = memScoped {
        val at = address(selector, kAudioDevicePropertyScopeOutput)
        val data = alloc<UIntVar>().apply { value = v }
        AudioObjectSetPropertyData(id, at.ptr, 0u, null, sizeOf<UIntVar>().convert(), data.ptr)
        Unit
    }

    /** The volume the menu bar's slider moves. */
    private val VOLUME: UInt = kAudioHardwareServiceDeviceProperty_VirtualMainVolume

    // macOS 14.2's list of the programs that use sound, by their four-character codes: older SDK headers do not name them.
    private const val PROCESS_LIST: UInt = 0x70727323u // 'prs#'
    private const val PROCESS_PID: UInt = 0x70706964u // 'ppid'
    private const val PROCESS_RUNNING_OUTPUT: UInt = 0x7069726Fu // 'piro'
}
