package ru.prom.im2300pro.export

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import ru.prom.im2300pro.protocol.ArchiveRow
import ru.prom.im2300pro.protocol.DevicePassport
import ru.prom.im2300pro.protocol.ImArchiveType
import java.io.File
import java.time.format.DateTimeFormatter
import java.util.Locale

object ReportExporter {
    private val dtFmt = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss")

    fun exportAndShareCsv(
        context: Context,
        passport: DevicePassport,
        archiveType: ImArchiveType,
        rows: List<ArchiveRow>
    ) {
        val sb = StringBuilder()
        // UTF-8 BOM для корректного открытия кириллицы в Microsoft Excel
        sb.append('\uFEFF')
        sb.appendLine("ОТЧЕТ О ПОТРЕБЛЕНИИ ЭНЕРГОРЕСУРСОВ (ИМ2300 PRO)")
        sb.appendLine("Модель прибора;${passport.modelCode}")
        sb.appendLine("Заводской номер;${passport.serialNumber}")
        sb.appendLine("Тип архива;${archiveType.title}")
        sb.appendLine("Порядок байт;${passport.byteOrder.label}")
        sb.appendLine()

        val headers = mutableListOf("№", "Дата и время")
        if (archiveType == ImArchiveType.EVENTS || archiveType == ImArchiveType.CONFIG_LOG) {
            headers.add("Описание события")
            headers.add("Значение")
        } else {
            passport.channels.forEach { ch ->
                headers.add("${ch.symbol} (${ch.unit})")
            }
        }
        sb.appendLine(headers.joinToString(";"))

        for (row in rows) {
            val line = mutableListOf(row.recordNumber.toString(), row.timestamp.format(dtFmt))
            if (row.eventText != null) {
                line.add(row.eventText)
                line.add(String.format(Locale.US, "%.3f", row.values["Значение"] ?: 0f))
            } else {
                passport.channels.forEach { ch ->
                    val v = row.values[ch.symbol]
                    line.add(if (v != null) String.format(Locale.US, "%.4f", v) else "")
                }
            }
            sb.appendLine(line.joinToString(";"))
        }

        val fileName = "IM2300_${passport.serialNumber}_${archiveType.name}.csv"
        val file = File(context.cacheDir, fileName)
        file.writeText(sb.toString(), Charsets.UTF_8)

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(shareIntent, "Отправить отчет ИМ2300"))
    }
}
