package ru.prom.im2300pro.transport

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import ru.prom.im2300pro.protocol.ProtocolLogger
import java.io.ByteArrayOutputStream

object MoxaFirmwareLoader {

    /**
     * Проверяет, находится ли UPort в "холодном" состоянии (режим загрузчика TI TUSB3410).
     * У холодного чипа на 0-м интерфейсе только 1 эндпоинт (Bulk OUT для заливки прошивки),
     * а у прошитого — 3 эндпоинта (Bulk IN, Bulk OUT, Interrupt IN).
     */
    fun isColdBootloader(device: UsbDevice): Boolean {
        if (device.vendorId != 0x110A) return false
        if (device.interfaceCount == 0) return true
        return device.getInterface(0).endpointCount < 2
    }

    /**
     * Извлекает бинарный образ прошивки из классов mxuportapi.jar (Mxu1150fw1/fw2 и др.)
     * и загружает его напрямую в ОЗУ чипа через UsbDeviceConnection.
     */
    fun downloadFirmwareDirect(usbManager: UsbManager, device: UsbDevice): Boolean {
        val pid = device.productId
        ProtocolLogger.log("Извлечение микрокода из mxuportapi.jar для PID=0x${pid.toString(16).uppercase()}...")

        val fwBytes = extractFirmwareFromJar(pid)
        if (fwBytes == null || fwBytes.isEmpty()) {
            ProtocolLogger.log("Не удалось извлечь микрокод для PID=0x${pid.toString(16)}")
            return false
        }
        ProtocolLogger.log("Микрокод извлечен (${fwBytes.size} байт). Открытие USB-интерфейса загрузчика...")

        val conn = usbManager.openDevice(device)
        if (conn == null) {
            ProtocolLogger.log("Не удалось открыть UsbDeviceConnection (нет прав)")
            return false
        }

        try {
            val intf = device.getInterface(0)
            if (!conn.claimInterface(intf, true)) {
                ProtocolLogger.log("Не удалось захватить интерфейс 0 загрузчика")
                return false
            }

            val outEndpoint = (0 until intf.endpointCount)
                .map { intf.getEndpoint(it) }
                .firstOrNull { it.direction == UsbConstants.USB_DIR_OUT && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }

            if (outEndpoint == null) {
                ProtocolLogger.log("Bulk OUT эндпоинт не найден")
                return false
            }

            // Формируем пакет для загрузчика TI TUSB3410:
            // [len_low, len_high, checksum] + [fwBytes]
            val len = fwBytes.size
            var checksum = 0
            for (b in fwBytes) {
                checksum = (checksum + (b.toInt() and 0xFF)) and 0xFF
            }

            val packet = ByteArray(3 + len)
            packet[0] = (len and 0xFF).toByte()
            packet[1] = ((len shr 8) and 0xFF).toByte()
            packet[2] = checksum.toByte()
            System.arraycopy(fwBytes, 0, packet, 3, len)

            // Отправляем прошивку блоками по 4096 байт
            var offset = 0
            while (offset < packet.size) {
                val chunkLen = minOf(4096, packet.size - offset)
                val sent = conn.bulkTransfer(outEndpoint, packet, offset, chunkLen, 3000)
                if (sent < 0) {
                    ProtocolLogger.log("Ошибка bulkTransfer при заливке прошивки на смещении $offset")
                    return false
                }
                offset += sent
            }

            ProtocolLogger.log("Прошивка успешно загружена в MOXA UPort! Ожидание перезагрузки чипа...")
            conn.releaseInterface(intf)
            return true
        } catch (e: Throwable) {
            ProtocolLogger.log("Исключение при загрузке прошивки: ${e.message}")
            return false
        } finally {
            conn.close()
        }
    }

    /**
     * Достает байты прошивки из классов Mxu1150fw1 / Mxu1150fw2 (или других моделей UPort)
     * внутри подключенного mxuportapi.jar через Reflection.
     */
    private fun extractFirmwareFromJar(pid: Int): ByteArray? {
        // Сначала пробуем через официальный FirmwareCollection из mxuportapi.jar
        runCatching {
            val fcClass = Class.forName("com.moxa.mxuportapi.FirmwareCollection")
            val instance = fcClass.getDeclaredConstructor().newInstance()
            for (method in fcClass.declaredMethods) {
                method.isAccessible = true
                if (method.parameterTypes.size == 1 && method.parameterTypes[0] == Int::class.javaPrimitiveType) {
                    val res = method.invoke(instance, pid)
                    if (res is ByteArray && res.size > 1000) return res
                    if (res != null) {
                        for (field in res.javaClass.declaredFields) {
                            field.isAccessible = true
                            val valObj = field.get(res)
                            if (valObj is ByteArray && valObj.size > 1000) return valObj
                        }
                    }
                }
            }
        }

        // Резервный прямой сбор из классов Mxu1150fw1 / Mxu1150fw2 (и др.)
        val prefix = when (pid) {
            0x1110 -> "com.moxa.mxuportapi.Mxu1110fw"
            0x1130 -> "com.moxa.mxuportapi.Mxu1130fw"
            0x1131 -> "com.moxa.mxuportapi.Mxu1130Ifw"
            0x1150 -> "com.moxa.mxuportapi.Mxu1150fw"
            0x1151 -> "com.moxa.mxuportapi.Mxu1150Ifw"
            else -> "com.moxa.mxuportapi.Mxu1150fw"
        }

        val out = ByteArrayOutputStream()
        for (part in 1..4) {
            val cls = runCatching { Class.forName("$prefix$part") }.getOrNull() ?: break
            val obj = runCatching { cls.getDeclaredConstructor().newInstance() }.getOrNull()
            for (field in cls.declaredFields) {
                field.isAccessible = true
                val data = runCatching { field.get(obj) }.getOrNull()
                if (data is ByteArray) {
                    out.write(data)
                } else if (data is IntArray) {
                    for (v in data) out.write(v and 0xFF)
                }
            }
        }
        return if (out.size() > 1000) out.toByteArray() else null
    }
}
