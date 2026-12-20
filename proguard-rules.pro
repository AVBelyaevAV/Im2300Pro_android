# ==============================================================================
# ProGuard / R8 Rules для проекта ИМ2300 PRO (ru.prom.im2300pro)
# ==============================================================================

# 1. Room Database, DAO и сущности таблиц
-keep class ru.prom.im2300pro.data.local.** { *; }
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class ru.prom.im2300pro.data.local.AppDatabase { *; }
-keep class ru.prom.im2300pro.data.local.AppDatabase_Impl { *; }
-keep @androidx.room.Entity class *
-keep @androidx.room.Dao interface *
-dontwarn androidx.room.paging.**

# 2. Модели протокола ИМ2300 и справочники каналов
-keep class ru.prom.im2300pro.protocol.** { *; }
-keep class ru.prom.im2300pro.data.ChannelComparisonResult { *; }

# 3. Kotlin Coroutines (защита диспетчеров и обработчиков исключений)
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-dontwarn kotlinx.coroutines.flow.**
-dontwarn java.lang.instrument.ClassFileTransformer
-dontwarn sun.misc.SignalHandler
-dontwarn java.lang.instrument.Instrumentation
-dontwarn sun.misc.Signal

# 4. Android JSON сериализация (паспорта каналов и архивные значения)
-keep class org.json.** { *; }

# 5. USB Serial for Android (резервные драйверы для FTDI / CP210x / CH340 / PL2303 / CDC-ACM)
-keep class com.hoho.android.usbserial.** { *; }
-keep class com.hoho.android.usbserial.driver.** { *; }
-keep class com.hoho.android.usbserial.util.** { *; }
-dontwarn com.hoho.android.usbserial.**

# 6. Официальный MOXA UPort Android SDK (mxuportapi.jar)
#    Классы SDK вызываются через reflection, поэтому R8 не должен их удалять.
-keep class com.moxa.** { *; }
-keep class moxa.** { *; }
-keep class com.mxuport.** { *; }
-keep class com.moxa.mxuport.** { *; }
-keep class com.moxa.mxuportapi.** { *; }
-dontwarn com.moxa.**
-dontwarn moxa.**
-dontwarn com.mxuport.**

# 7. Сохранение номеров строк в стектрейсах для диагностики сбоев
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile