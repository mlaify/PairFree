@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.omegadestroyer.pairfree.macos

import io.github.omegadestroyer.pairfree.bluetooth.Paired
import io.github.omegadestroyer.pairfree.brands.Brands
import io.github.omegadestroyer.pairfree.protocol.Identify
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import platform.IOBluetooth.IOBluetoothDevice
import platform.IOBluetooth.IOBluetoothSDPDataElement
import platform.IOBluetooth.IOBluetoothSDPServiceRecord

/** A device macOS has paired, as the brands identify earbuds: its address ("A4:C1:39:..."), its name and the services it lists. */
internal class MacDeviceRecord(val address: String, val name: String, val uuids: List<String>)

private val audioServiceUuids = setOf(
    "0000110a-0000-1000-8000-00805f9b34fb",
    "0000110b-0000-1000-8000-00805f9b34fb",
    "00001108-0000-1000-8000-00805f9b34fb",
    "0000111e-0000-1000-8000-00805f9b34fb",
)

/** SDP's attribute for the classes of a service, and its element types for a UUID and for a list. */
private const val SERVICE_CLASS_ID_LIST = 0x0001
private const val TYPE_UUID = 3
private const val TYPE_SEQUENCE = 6

/**
 * The devices macOS has paired, with the services it read from each when it last connected. Call it on the main queue ([onMain]),
 * like everything of IOBluetooth.
 */
internal fun pairedRecords(): List<MacDeviceRecord> =
    IOBluetoothDevice.pairedDevices().orEmpty().filterIsInstance<IOBluetoothDevice>().mapNotNull { device ->
        val address = device.addressString?.replace('-', ':')?.uppercase() ?: return@mapNotNull null
        val uuids = device.services.orEmpty().filterIsInstance<IOBluetoothSDPServiceRecord>().flatMap(::serviceClasses).distinct()
        MacDeviceRecord(address, device.name ?: address, uuids)
    }

/** The service class UUIDs of one SDP record, each as 36 lower case characters. */
private fun serviceClasses(record: IOBluetoothSDPServiceRecord): List<String> {
    val classes = record.getAttributeDataElement(SERVICE_CLASS_ID_LIST.convert()) ?: return emptyList()
    return uuidsOf(classes)
}

private fun uuidsOf(element: IOBluetoothSDPDataElement): List<String> = when (element.getTypeDescriptor().toInt()) {
    TYPE_UUID -> listOfNotNull(uuidText(element))
    TYPE_SEQUENCE -> element.getArrayValue().orEmpty().filterIsInstance<IOBluetoothSDPDataElement>().flatMap(::uuidsOf)
    else -> emptyList()
}

private fun uuidText(element: IOBluetoothSDPDataElement): String? {
    // Short UUIDs are widened to the 128 bits the brands compare.
    val full = element.getUUIDValue()?.getUUIDWithLength(16.convert()) ?: return null
    val pointer = full.bytes ?: return null
    if (full.length.toInt() != 16) return null
    val hex = pointer.reinterpret<ByteVar>().readBytes(16).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
}

/** The record as earbuds PairFree can control, or null: not an audio device, or of no brand it knows. */
internal fun MacDeviceRecord.toPaired(): Paired? {
    if (uuids.none { it in audioServiceUuids }) return null
    val maker = Identify.maker(name, uuids) ?: return null
    return Brands[maker].paired(address, name, uuids)
}
