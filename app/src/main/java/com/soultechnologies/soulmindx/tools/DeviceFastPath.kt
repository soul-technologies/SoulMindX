package com.soultechnologies.soulmindx.tools
import com.soultechnologies.soulmindx.ui.i18n.t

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
        val run: suspend () -> String,
        /** When the app is not sure which app he meant, the names to offer as chips. */
        val candidates: List<String> = emptyList()
    )

    /** The installed apps, read once: scanning every package per message was main-thread work. */
    @Volatile
    private var cachedApps: List<Pair<String, String>>? = null

    private fun installedApps(context: Context): List<Pair<String, String>> {
        cachedApps?.let { return it }
        val pm = context.packageManager
        val apps = pm.getInstalledApplications(0).mapNotNull { info ->
            val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName)
            if (runCatching { pm.getLaunchIntentForPackage(info.packageName) }.getOrNull() == null) {
                null
            } else {
                label to info.packageName
            }
        }.distinctBy { it.first }
        cachedApps = apps
        return apps
    }

    /** True when the sentence is addressed to an app by name, in Arabic or in English. */
    suspend fun match(context: Context, raw: String): Command? = kotlinx.coroutines.withContext(
        kotlinx.coroutines.Dispatchers.Default
    ) {
        val text = raw.trim()
        if (text.isEmpty()) return@withContext null
        val lower = text.lowercase()
        openApp(context, text, lower)
            ?: torch(context, lower)
            ?: volume(context, lower)
            ?: wifiBluetooth(context, lower)
            ?: reminder(context, text)
            ?: alarm(context, text, lower)
            ?: call(context, text, lower)
            ?: message(context, text, lower)
    }

    /**
     * Arabic as people type it: diacritics and tatweel dropped, alef/ya/ta-marbuta unified,
     * spaces and hyphens removed, so "فيسبُوك" and "فيس بوك" are the same word.
     */
    fun normalize(input: String): String = input.trim().lowercase()
        .replace(Regex("[\u064B-\u065F\u0670\u06D6-\u06ED\u0640]"), "")
        .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ٱ', 'ا')
        .replace('ى', 'ي').replace('ئ', 'ي').replace('ؤ', 'و').replace('ة', 'ه')
        .replace(Regex("[\\s\\-_]+"), "")

    /** Arabic name to the words the app's own label or package is likely to contain. */
    private val ALIASES = mapOf(
        "فيسبوك" to listOf("facebook"), "فيس" to listOf("facebook"),
        "واتساب" to listOf("whatsapp"), "واتس" to listOf("whatsapp"),
        "يوتيوب" to listOf("youtube"), "كروم" to listOf("chrome"),
        "كاميرا" to listOf("camera"), "معرض" to listOf("gallery", "photos", "miui"),
        "اعدادات" to listOf("settings"), "تليفون" to listOf("phone", "dialer"),
        "اتصال" to listOf("phone", "dialer"), "رسائل" to listOf("messages", "sms"),
        "تيليجرام" to listOf("telegram"), "انستجرام" to listOf("instagram"),
        "تيكتوك" to listOf("tiktok", "musically"), "خرائط" to listOf("maps"),
        "ساعه" to listOf("clock"), "حاسبه" to listOf("calculator"),
        "بلايستور" to listOf("vending", "play"), "جيميل" to listOf("gmail"),
        "ملفات" to listOf("files"), "كالندر" to listOf("calendar"),
        "تويتر" to listOf("twitter", "x.android"), "اكس" to listOf("twitter"),
        "سناب" to listOf("snapchat"), "فايبر" to listOf("viber"),
        "تلجرام" to listOf("telegram"), "سبوتيفاي" to listOf("spotify"),
        "نتفليكس" to listOf("netflix"), "زووم" to listOf("zoom"),
    )

    /** Arabic letters to the Latin letters they are usually typed as, as a last resort. */
    private fun transliterate(text: String): String {
        val map = mapOf(
            'ا' to "a", 'ب' to "b", 'ت' to "t", 'ث' to "th", 'ج' to "j", 'ح' to "h",
            'خ' to "kh", 'د' to "d", 'ذ' to "z", 'ر' to "r", 'ز' to "z", 'س' to "s",
            'ش' to "sh", 'ص' to "s", 'ض' to "d", 'ط' to "t", 'ظ' to "z", 'ع' to "a",
            'غ' to "gh", 'ف' to "f", 'ق' to "q", 'ك' to "k", 'ل' to "l", 'م' to "m",
            'ن' to "n", 'ه' to "h", 'و' to "o", 'ي' to "i"
        )
        return text.map { map[it] ?: it.toString() }.joinToString("")
    }

    /** How alike two words are: shared bigrams over the longer word's bigrams. */
    private fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        if (a.length >= 3 && b.contains(a)) return 0.9
        if (b.length >= 3 && a.contains(b)) return 0.85
        val pairsA = a.windowed(2).toSet()
        val pairsB = b.windowed(2).toSet()
        if (pairsA.isEmpty() || pairsB.isEmpty()) return 0.0
        return (2.0 * pairsA.intersect(pairsB).size) / (pairsA.size + pairsB.size)
    }

    /** What a sentence resolved to: one app, or a short list when it is ambiguous. */
    data class AppChoice(val label: String, val packageName: String, val candidates: List<String>)

    /**
     * Picks the app a name means, out of the installed ones, with no Android dependency so the
     * resolution can be tested on its own. Returns null when nothing is close, which is the
     * caller's cue to let the model answer the sentence instead of refusing it.
     */
    internal fun chooseApp(target: String, apps: List<Pair<String, String>>): AppChoice? {
        val wanted = normalize(target)
        if (wanted.isEmpty()) return null
        // "الإعدادات" and "اعدادات" are the same word once the article is off.
        val bare = wanted.removePrefix("ال").ifEmpty { wanted }
        val keywords = (ALIASES[wanted].orEmpty() + ALIASES[bare].orEmpty() + listOf(wanted, bare)).distinct()

        fun matches(name: String): Boolean =
            normalize(name) == wanted || keywords.any { normalize(name).contains(normalize(it)) }

        apps.firstOrNull { (label, pkg) -> matches(label) || matches(pkg) }
            ?.let { return AppChoice(it.first, it.second, emptyList()) }

        val latin = transliterate(wanted)
        apps.firstOrNull { (label, pkg) ->
            normalize(label).contains(latin) || normalize(pkg).contains(latin)
        }?.let { return AppChoice(it.first, it.second, emptyList()) }

        val ranked = apps
            .map { (label, pkg) ->
                val score = maxOf(
                    similarity(wanted, normalize(label)),
                    similarity(latin, normalize(label)),
                    similarity(wanted, normalize(pkg)),
                    keywords.maxOfOrNull { similarity(normalize(it), normalize(label)) } ?: 0.0
                )
                Triple(label, pkg, score)
            }
            .filter { it.third >= 0.45 }
            .sortedByDescending { it.third }
            .take(3)

        return when {
            ranked.isEmpty() -> null
            ranked.size == 1 -> AppChoice(ranked[0].first, ranked[0].second, emptyList())
            else -> AppChoice(ranked[0].first, ranked[0].second, ranked.map { it.first })
        }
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

        fun launch(label: String, packageName: String): Command = Command(
            name = "open_app",
            description = "فتح تطبيق: $label",
            target = label,
            argumentsJson = "{\"target\":\"$label\"}",
            run = {
                val intent = context.packageManager.getLaunchIntentForPackage(packageName)
                if (intent == null) {
                    "مفيش تطبيق اسمه \"$label\" متسطّب على الموبايل، فمفيش حاجة أفتحها."
                } else {
                    runCatching {
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                    }.fold(
                        onSuccess = { "فتحت $label." },
                        onFailure = { "مش قادر أفتح $label: ${it.message ?: "خطأ غير معروف"}." }
                    )
                }
            }
        )

        val apps = installedApps(context)
        val choice = chooseApp(target, apps) ?: return null
        val launched = launch(choice.label, choice.packageName)
        if (choice.candidates.isEmpty()) return launched
        return Command(
            name = "open_app",
            description = "فتح تطبيق: $target",
            target = target,
            argumentsJson = "{\"target\":\"$target\"}",
            candidates = choice.candidates,
            run = {
                "تقصد أنهي واحد؟ " + choice.candidates.joinToString("، ") +
                    "\nدوس على الاسم اللي تحت أو اكتبه وأنا أفتحه."
            }
        )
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

    /**
     * "فكرني بعد ١٠ دقايق إن أتصل بأمي". The Reminders screen tells him to type that sentence, so
     * it has to work without a model: the time is read here and the reminder goes through the same
     * store and alarm as a reminder he adds by hand, with his default arrival shape.
     */
    private fun reminder(context: Context, text: String): Command? {
        val parsed = com.soultechnologies.soulmindx.tools.ReminderParser.parse(text) ?: return null
        if (parsed.readings.size > 1) {
            // Two honest readings beat one guess: a reminder at the wrong hour is a real mistake.
            val readings = parsed.readings
            return Command(
                name = "set_reminder",
                description = "تذكير: ${readings.first().title}",
                target = readings.first().title,
                argumentsJson = "{}",
                candidates = readings.map { it.timeWords },
                run = {
                    "تقصد أنهي وقت؟ " + readings.joinToString(" ولا ") { it.timeWords } +
                        "\nاكتب الوقت اللي تقصده وأنا أظبط التذكير."
                }
            )
        }
        val reading = parsed.readings.first()
        val store = com.soultechnologies.soulmindx.reminder.ReminderStore(context)
        val scheduler = com.soultechnologies.soulmindx.reminder.ReminderScheduler(context)
        val mode = store.defaultMode()
        return Command(
            name = "set_reminder",
            description = "تذكير: ${reading.title} — ${com.soultechnologies.soulmindx.tools.ReminderParser.describe(reading.at)} (${t(mode.label)})",
            target = reading.title,
            argumentsJson = "{\"title\":\"${reading.title}\",\"at\":${reading.at}}",
            run = {
                val reminder = store.add(reading.title, reading.at, mode)
                val scheduled = scheduler.schedule(reminder)
                val when_ = com.soultechnologies.soulmindx.tools.ReminderParser.describe(reminder.triggerAt)
                if (scheduled) {
                    "تمام، هفكّرك: ${reminder.title} — $when_ (${t(mode.label)})."
                } else {
                    "سجّلت التذكير: ${reminder.title} — $when_، بس النظام رفض يظبط المنبّه، فمش هيرن لوحده."
                }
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
        val label = String.format(java.util.Locale.US, "%02d:%02d", hour, minute)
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
