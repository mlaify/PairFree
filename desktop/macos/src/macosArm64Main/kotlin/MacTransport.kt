@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.omegadestroyer.pairfree.macos

import io.github.omegadestroyer.pairfree.bluetooth.ControlLink
import io.github.omegadestroyer.pairfree.bluetooth.Paired
import io.github.omegadestroyer.pairfree.brands.GattChannel
import io.github.omegadestroyer.pairfree.brands.GattSpec
import io.github.omegadestroyer.pairfree.brands.LeTarget
import io.github.omegadestroyer.pairfree.brands.LocalTime
import io.github.omegadestroyer.pairfree.brands.PlatformInfo
import io.github.omegadestroyer.pairfree.brands.QcyFound
import io.github.omegadestroyer.pairfree.brands.Transport
import io.github.omegadestroyer.pairfree.protocol.jbl.JblModel
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.io.IOException
import platform.IOBluetooth.IOBluetoothHostController
import platform.Foundation.NSHost
import platform.Foundation.NSProcessInfo
import platform.posix.localtime
import platform.posix.time
import platform.posix.time_tVar

/**
 * macOS' Bluetooth as the brands open their channels through it. So far: the classic serial channel ([MacRfcommLink], over
 * IOBluetooth) and the paired devices macOS knows ([pairedRecords]). Bluetooth LE (CoreBluetooth) is not written yet, so the
 * brands that need it (JBL, QCY, some Sennheiser) do not connect.
 */
class MacTransport : Transport {
    /**
     * Whether the Mac's Bluetooth is switched on, as [devices] last read it on the main queue (IOBluetooth is used nowhere else);
     * true until the first reading, so that a start with Bluetooth on does not wait for one.
     */
    @kotlin.concurrent.Volatile
    private var powered = true

    override val isOn: Boolean get() = powered

    override fun notPermitted(failure: Throwable): Boolean = false

    override fun hiddenBySystem(failure: Throwable): Boolean = false

    override fun deviceFacts(address: String): List<Pair<String, String>> = emptyList()

    override val hasLe: Boolean get() = false

    override val mayScan: Boolean get() = false

    override val opensAppleChannel: Boolean get() = false

    override fun isLeOnly(address: String): Boolean = false

    override fun hostName(): String? = NSHost.currentHost().localizedName?.takeIf(String::isNotBlank)

    override fun localTime(): LocalTime? = memScoped {
        val seconds = alloc<time_tVar>()
        seconds.value = time(null)
        val parts = localtime(seconds.ptr) ?: return null
        LocalTime(
            year = parts.pointed.tm_year + 1900,
            month = parts.pointed.tm_mon + 1,
            day = parts.pointed.tm_mday,
            weekday = parts.pointed.tm_wday,
            hour = parts.pointed.tm_hour,
            minute = parts.pointed.tm_min,
            second = parts.pointed.tm_sec,
        )
    }

    override fun at(address: String): LeTarget = MacLeTarget(address)

    override fun serial(address: String, uuid: String, log: (String) -> Unit): ControlLink = MacRfcommLink(address, uuid, log)

    /** The paired earbuds macOS knows, by the services it read from them when they last connected. */
    suspend fun devices(): List<Paired> = onMain {
        powered = bluetoothPowered(IOBluetoothHostController.defaultController()?.powerState?.toInt())
        pairedRecords()
    }.mapNotNull(MacDeviceRecord::toPaired).sortedBy { it.name }

    override fun gatt(target: LeTarget, spec: GattSpec, log: (String) -> Unit): GattChannel =
        throw IOException("this ${io.github.omegadestroyer.pairfree.shell.Brand.NAME} build cannot open Bluetooth LE services on macOS yet")

    override fun envelopeGatt(target: LeTarget, service: String, log: (String) -> Unit): ControlLink =
        throw IOException("this ${io.github.omegadestroyer.pairfree.shell.Brand.NAME} build cannot open Bluetooth LE services on macOS yet")

    override fun appleChannel(address: String, log: (String) -> Unit): ControlLink =
        throw IOException("macOS itself talks to AirPods")

    override suspend fun findJbl(model: JblModel, address: String, log: (String) -> Unit): LeTarget? = null

    override suspend fun findQcy(company: Int, address: String, log: (String) -> Unit): QcyFound? = null

    override suspend fun findSennheiser(names: List<String>, address: String, log: (String) -> Unit): LeTarget? = null

    override suspend fun findNamedLe(names: List<String>, address: String, log: (String) -> Unit): LeTarget? = null

    companion object {
        /** What the connection and the reports say about this computer. */
        val platform = PlatformInfo(
            os = "macOS",
            osAndDevice = "macOS " + NSProcessInfo.processInfo.operatingSystemVersionString,
            madeBySamsung = false,
            androidSdk = 0,
            hostLabel = "Computer",
            host = "Mac",
        )
    }
}

/**
 * Whether Bluetooth is on, from the controller's power state (kBluetoothHCIPowerStateON is 1, OFF 0, and 2 says the Mac has no
 * usable controller). A Mac that gives no controller object at all (null) is taken as on: opening a channel then says what is
 * wrong, which is better than telling the user to switch on something that may be on.
 */
internal fun bluetoothPowered(powerState: Int?): Boolean = powerState == null || powerState == 1

internal class MacLeTarget(override val address: String) : LeTarget
