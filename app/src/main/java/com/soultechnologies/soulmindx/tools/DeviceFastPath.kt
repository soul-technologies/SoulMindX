package com.soultechnologies.soulmindx.tools

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings as AndroidSettings

/**
 * The commands the phone can carry out itself, worked out before any model runs.
 *
 * A small on-device model cannot be relied on to emit a tool call, so "افتح فيسبوك" has to open
 * Facebook anyway: this reads the sentence, finds the app, the alarm, the torch or the volume,
 * and does it. Nothing here runs by itself - the caller puts the command through the same
 * approval gate the model's tool calls go through, and a name that matches several apps is
 * asked about instead of guessed.
 */
object DeviceFastPath {

    /** One understood command: what to show for approval, and what running it reports back. */
    data class Command(
        val name: String,
        val description: String,
        val target: String,
        val argumentsJson: String,
        val run: suspend () -> String
    )

    fun match(context: Context, raw: String): Command? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val lower = text.lowercase()
        return openApp(context, text, lower)
            ?: torch(context, lower)
            ?: volume(context, lower)
            ?: wifiBluetooth(context, lower)
            ?: alarm(context, text, lower)
            ?: call(context, text, lower)
            ?: message(context, text, lower)
    }

    private fun openApp(context: Context, text: String, lower: String): Command? {
        val prefix = listOf("افتح ", "شغل ", "شغّل ", "open ", "launch ", "start ")
            .firstOrNull { lower.startsWith(it) } ?: return null
        var target = text.substring(prefix.length).trim()
        listOf(" التطبيق", " app", " application").forEach { suffix ->
            if (target.lowercase().endsWith(suffix)) target = target.dropLast(suffix.length).trim()
        }
        if (target.isEmpty()) return null
        // Settings toggles start with the same verb and are handled further down.
        val toggles = listOf("الواي", "wifi", "البلوتوث", "bluetooth", "الفلاش", "الكشاف", "flashlight", "الصوت")
        if (toggles.any { target.lowercase().contains(it) }) return null

        val pm = context.packageManager
        val wanted = target.lowercase()
        val matches = pm.getInstalledApplications(0).mapNotNull { info ->
            val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName)
            val launch = runCatching { pm.getLaunchIntentForPackage(info.packageName) }.getOrNull()
            if (launch == null) return@mapNotNull null
            val hit = label.lowercase().contains(wanted) || info.packageName.lowercase().contains(wanted)
            if (hit) label to launch else null
        }.distinctBy { it.first }

        return when {
            matches.size == 1 -> {
                val (label, intent) = matches.first()
                Command(
                    name = "open_app",
                    description = "فتح تطبيق: $label",
                    target = label,
                    argumentsJson = "{\"target\":\"$label\"}",
                    run = {
                        runCatching {
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(intent)
                        }.fold(
                            onSuccess = { "فتحت $label." },
                            onFailure = { "مش قادر أفتح $label: ${it.message ?: "خطأ غير معروف"}." }
                        )
                    }
                )
            }
            matches.size > 1 -> {
                val names = matches.take(4).joinToString("، ") { it.first }
                Command(
                    name = "open_app",
                    description = "فتح تطبيق: $target",
                    target = target,
                    argumentsJson = "{\"target\":\"$target\"}",
                    run = { "في أكتر من تطبيق بالاسم ده: $names. قوللي أنهي واحد بالظبط وأنا أفتحه." }
                )
            }
            else -> Command(
                name = "open_app",
                description = "فتح تطبيق: $target",
                target = target,
                argumentsJson = "{\"target\":\"$target\"}",
                run = { "مفيش تطبيق اسمه \"$target\" متسطّب على الموبايل، فمفيش حاجة أفتحها." }
            )
        }
    }

    private fun torch(context: Context, lower: String): Command? {
        val words = listOf("الفلاش", "الكشاف", "flashlight", "torch")
        if (words.none { lower.contains(it) }) return null
        val on = listOf("شغل", "شغّل", "افتح", "on", "turn on").any { lower.contains(it) }
        val off = listOf("اقفل", "قفل", "اطفي", "أطفي", "off", "turn off").any { lower.contains(it) }
        if (!on && !off) return null
        val wanted = on && !off
        return Command(
            name = "flashlight",
            description = if (wanted) "تشغيل الكشاف" else "قفل الكشاف",
            target = if (wanted) "on" else "off",
            argumentsJson = "{\"target\":\"${if (wanted) "on" else "off"}\"}",
            run = {
                runCatching {
                    val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                    val id = manager.cameraIdList.firstOrNull { camera ->
                        manager.getCameraCharacteristics(camera)
                            .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                    } ?: error("الكاميرا الخلفية مش بتدعم كشاف")
                    manager.setTorchMode(id, wanted)
                }.fold(
                    onSuccess = { if (wanted) "شغلت الكشاف." else "قفلت الكشاف." },
                    onFailure = { "مش قادر أتحكم في الكشاف: ${it.message ?: "خطأ غير معروف"}." }
                )
            }
        )
    }

    private fun volume(context: Context, lower: String): Command? {
        if (!lower.contains("الصوت") && !lower.contains("volume")) return null
        val up = listOf("علي", "علّي", "زود", "ارفع", "up").any { lower.contains(it) }
        val down = listOf("وطي", "قلل", "اخفض", "down").any { lower.contains(it) }
        if (up == down) return null
        return Command(
            name = "volume",
            description = if (up) "رفع الصوت" else "تخفيض الصوت",
            target = if (up) "up" else "down",
            argumentsJson = "{\"target\":\"${if (up) "up" else "down"}\"}",
            run = {
                runCatching {
                    val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    audio.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                        AudioManager.FLAG_SHOW_UI
                    )
                    val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    if (up) "علّيت الصوت ($now من $max)." else "وطّيت الصوت ($now من $max)."
                }.getOrElse { "مش قادر أعدّل الصوت: ${it.message ?: "خطأ غير معروف"}." }
            }
        )
    }

    private fun wifiBluetooth(context: Context, lower: String): Command? {
        val wifi = lower.contains("الواي") || lower.contains("wifi") || lower.contains("wi-fi")
        val bluetooth = lower.contains("البلوتوث") || lower.contains("bluetooth")
        if (!wifi && !bluetooth) return null
        val toggleWords = listOf("شغل", "شغّل", "افتح", "اقفل", "قفل", "on", "off")
        if (toggleWords.none { lower.contains(it) }) return null
        return Command(
            name = if (wifi) "wifi_panel" else "bluetooth_panel",
            description = if (wifi) "فتح لوحة الواي فاي" else "فتح إعدادات البلوتوث",
            target = if (wifi) "wifi" else "bluetooth",
            argumentsJson = "{\"target\":\"${if (wifi) "wifi" else "bluetooth"}\"}",
            run = {
                runCatching {
                    val intent = if (wifi) {
                        if (Build.VERSION.SDK_INT >= 29) Intent(AndroidSettings.Panel.ACTION_INTERNET_CONNECTIVITY)
                        else Intent(AndroidSettings.ACTION_WIFI_SETTINGS)
                    } else {
                        Intent(AndroidSettings.ACTION_BLUETOOTH_SETTINGS)
                    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                }.fold(
                    onSuccess = {
                        if (wifi) "فتحت لوحة الواي فاي. أندرويد مش بيسمح للتطبيق يفتحها ويقفلها من غير لمسك، فالتبديل بإيدك."
                        else "فتحت إعدادات البلوتوث، والتبديل من هناك."
                    },
                    onFailure = { "مش قادر أفتح الإعداد: ${it.message ?: "خطأ غير معروف"}." }
                )
            }
        )
    }

    private fun alarm(context: Context, text: String, lower: String): Command? {
        val asks = listOf("منبه", "نبهني", "صحيني", "alarm", "wake me").any { lower.contains(it) }
        if (!asks) return null
        val time = Regex("(\\d{1,2})(?::(\\d{2}))?").find(text) ?: return null
        var hour = time.groupValues[1].toIntOrNull() ?: return null
        val minute = time.groupValues[2].toIntOrNull() ?: 0
        val pm = listOf("بعد الضهر", "مساء", "بالليل", "pm").any { lower.contains(it) }
        val am = listOf("الصبح", "صباح", "am").any { lower.contains(it) }
        if (pm && hour in 1..11) hour += 12
        if (am && hour == 12) hour = 0
        if (hour !in 0..23 || minute !in 0..59) return null
        val label = String.format("%02d:%02d", hour, minute)
        return Command(
            name = "set_alarm",
            description = "ضبط منبه $label",
            target = label,
            argumentsJson = "{\"target\":\"$label\"}",
            run = {
                runCatching {
                    context.startActivity(
                        Intent(AlarmClock.ACTION_SET_ALARM)
                            .putExtra(AlarmClock.EXTRA_HOUR, hour)
                            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }.fold(
                    onSuccess = { "ظبطت منبه $label." },
                    onFailure = { "مش قادر أظبط المنبه: ${it.message ?: "خطأ غير معروف"}." }
                )
            }
        )
    }

    private fun call(context: Context, text: String, lower: String): Command? {
        val prefix = listOf("اتصل ب", "اتصل ", "كلم ", "call ", "dial ").firstOrNull { lower.startsWith(it) } ?: return null
        val target = text.substring(prefix.length).trim()
        if (target.isEmpty()) return null
        val digits = target.filter { it.isDigit() || it == '+' }
        return Command(
            name = "dial",
            description = "اتصال: $target",
            target = target,
            argumentsJson = "{\"target\":\"$target\"}",
            run = {
                val intent = if (digits.length >= 5) {
                    Intent(Intent.ACTION_DIAL, Uri.parse("tel:$digits"))
                } else {
                    // Finding a contact by name needs the contacts permission; opening the list
                    // is honest, guessing a number would not be.
                    Intent(Intent.ACTION_VIEW, Uri.parse("content://contacts/people/"))
                }
                runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .fold(
                        onSuccess = {
                            if (digits.length >= 5) "فتحت لوحة الاتصال بـ $target، دوس اتصال."
                            else "فتحت جهات الاتصال. مش قادر أدور بالاسم من غير إذن جهات الاتصال، فاختار الرقم من هناك."
                        },
                        onFailure = { "مش قادر أفتح الاتصال: ${it.message ?: "خطأ غير معروف"}." }
                    )
            }
        )
    }

    private fun message(context: Context, text: String, lower: String): Command? {
        val prefix = listOf("ابعت رسالة", "ابعت مسج", "sms ", "text ").firstOrNull { lower.startsWith(it) }
            ?: return null
        val target = text.substring(prefix.length).trim()
        return Command(
            name = "compose_message",
            description = "كتابة رسالة: ${target.ifBlank { "رسالة جديدة" }}",
            target = target,
            argumentsJson = "{\"target\":\"$target\"}",
            run = {
                val digits = target.filter { it.isDigit() || it == '+' }
                val uri = if (digits.length >= 5) Uri.parse("smsto:$digits") else Uri.parse("sms:")
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_SENDTO, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }.fold(
                    onSuccess = { "فتحت تطبيق الرسائل، اكتب الرسالة وابعت." },
                    onFailure = { "مش قادر أفتح الرسائل: ${it.message ?: "خطأ غير معروف"}." }
                )
            }
        )
    }
}
