package ru.prom.im2300pro.protocol

object ImCatalog {
    private val names = mapOf(
        0x08 to ("T" to "Температура"),
        0x10 to ("P" to "Давление избыточное"),
        0x18 to ("dP" to "Перепад давления"),
        0x20 to ("H" to "Удельная энтальпия"),
        0x28 to ("Qo" to "Объемный расход"),
        0x30 to ("Go" to "Объем"),
        0x31 to ("dGo" to "Приращение объема"),
        0x38 to ("Qm" to "Массовый расход"),
        0x40 to ("Gm" to "Масса"),
        0x41 to ("dGm" to "Приращение массы"),
        0x48 to ("Qn" to "Нормализованный расход газа"),
        0x50 to ("Gn" to "Нормализованный объем газа"),
        0x51 to ("dGn" to "Приращение норм. объема"),
        0x58 to ("Qt" to "Тепловая мощность"),
        0x59 to ("dQt" to "Разность тепловой мощности"),
        0x60 to ("Wt" to "Тепловая энергия"),
        0x68 to ("tm" to "Время наработки"),
        0x70 to ("Pa" to "Атмосферное давление"),
        0x78 to ("ts" to "Время нештатной ситуации"),
        0x80 to ("Sw" to "Слово состояния"),
        0x88 to ("Pb" to "Барометрическое давление"),
        0x90 to ("L" to "Уровень"),
        0x98 to ("N" to "Мощность"),
        0xA1 to ("Kpr" to "Коэффициент приведения"),
        0xA8 to ("Qd" to "Расход"),
        0xB0 to ("Ge" to "Электроэнергия"),
        0xB8 to ("Gr" to "Расход газа"),
        0xB9 to ("Ron" to "Плотность при норм. условиях"),
        0xC0 to ("Ro" to "Плотность"),
        0xC2 to ("Vb" to "Объем базовый"),
        0xC8 to ("Me" to "Влажность"),
        0xC9 to ("Fi" to "Относительная влажность"),
        0xD2 to ("V" to "Объем"),
        0xD4 to ("G" to "Масса"),
        0xD7 to ("U" to "Напряжение"),
        0xD8 to ("I" to "Ток"),
        0xD9 to ("R" to "Сопротивление"),
        0xE0 to ("F" to "Частота"),
        0xE8 to ("dT" to "Разность температур"),
        0xF0 to ("Qw" to "Тепловой поток"),
        0xF8 to ("Gw" to "Тепловая энергия")
    )

    private val units = mapOf(
        0x11 to "кгс/см²",
        0x12 to "кгс/м²",
        0x13 to "МПа",
        0x14 to "кПа",
        0x15 to "мм рт.ст.",
        0x21 to "Гкал",
        0x22 to "ГДж",
        0x23 to "МДж",
        0x27 to "Гкал/ч",
        0x28 to "ГДж/ч",
        0x29 to "МДж/ч",
        0x2D to "°C",
        0x31 to "м³",
        0x32 to "тыс. м³",
        0x33 to "л",
        0x37 to "н.м³",
        0x38 to "тыс. н.м³",
        0x41 to "кг",
        0x42 to "т",
        0x51 to "кг/м³",
        0x52 to "г/см³",
        0x53 to "т/м³",
        0x61 to "м",
        0x62 to "см",
        0x63 to "мм",
        0x64 to "км",
        0x71 to "В",
        0x72 to "мВ",
        0x73 to "кВ",
        0x76 to "мА",
        0x77 to "А",
        0x78 to "кА",
        0x7B to "Ом",
        0x7D to "Гц",
        0x7E to "кГц",
        0x81 to "кг/ч",
        0x82 to "т/ч",
        0x83 to "г/с",
        0x91 to "м³/ч",
        0x92 to "тыс. м³/ч",
        0x93 to "л/с",
        0x94 to "м³/мин",
        0x95 to "л/мин",
        0x97 to "н.м³/ч",
        0x98 to "тыс. н.м³/ч",
        0x99 to "н.м³/мин",
        0xA2 to "ч:мин",
        0xA5 to "%",
        0xB1 to "кВт·ч",
        0xB2 to "Вт·ч",
        0xB3 to "МВт·ч",
        0xB7 to "кВт",
        0xB8 to "Вт",
        0xB9 to "МВт",
        0xFF to "-"
    )

    private val events = mapOf(
        0x0001 to "Включение питания прибора",
        0x0002 to "Отключение питания прибора",
        0x0003 to "Выход параметра за верхний предел",
        0x0004 to "Выход параметра за нижний предел",
        0x0005 to "Обрыв датчика температуры / давления",
        0x0006 to "Отрицательная разность температур (dT < 0)",
        0x0007 to "Изменение уставки / константы оператором",
        0x0008 to "Коррекция системных часов"
    )

    fun getChannelSymbol(code: Int, subIdx: Int): String {
        val base = names[code]?.first ?: "Ch${code.toString(16).uppercase()}"
        return if (subIdx > 0) "$base$subIdx" else base
    }

    fun getChannelDescription(code: Int): String = names[code]?.second ?: "Измеряемый канал"

    fun getUnit(code: Int): String = units[code] ?: ""

    fun decodeEvent(code: Int): String = events[code] ?: "Событие 0x${code.toString(16).uppercase()}"
}