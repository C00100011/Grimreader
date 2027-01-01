package com.vdelaar.mylibby.ui.reader

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/** Dictionaries such as notadict and GoldenDict take a word this way (ColorDict started it); it is not in the Android SDK. */
private const val ACTION_DICTIONARY = "colordict.intent.action.SEARCH"
private const val EXTRA_DICTIONARY_QUERY = "EXTRA_QUERY"

/** An app on the device that takes text from other apps through [action]. */
data class TextApp(val packageName: String, val activity: String, val label: String, val action: String)

/** [main] are the translators, then the dictionaries; [other] is everything else that takes a piece of text. */
data class TextApps(val main: List<TextApp>, val other: List<TextApp>)

/** Lists every app once, under the most specific thing it does; [self] is this app. */
fun groupTextApps(translators: List<TextApp>, dictionaries: List<TextApp>, processText: List<TextApp>, self: String): TextApps {
    val seen = mutableSetOf(self)
    fun group(apps: List<TextApp>) = apps.filter { seen.add(it.packageName) }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    return TextApps(main = group(translators) + group(dictionaries), other = group(processText))
}

/** The installed apps a selection can be sent to. The manifest's queries element names the same actions. */
fun findTextApps(context: Context): TextApps {
    val pm = context.packageManager
    fun find(intent: Intent) = pm.queryIntentActivities(intent, 0).filter { it.activityInfo.exported }.map {
        TextApp(it.activityInfo.packageName, it.activityInfo.name, it.activityInfo.applicationInfo.loadLabel(pm).toString(), intent.action!!)
    }
    return groupTextApps(
        translators = find(Intent(Intent.ACTION_TRANSLATE)),
        dictionaries = find(Intent(ACTION_DICTIONARY)),
        processText = find(Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")),
        self = context.packageName,
    )
}

/** Hands [text] to [app]. */
fun textIntent(app: TextApp, text: String): Intent {
    val intent = Intent(app.action).setComponent(ComponentName(app.packageName, app.activity))
    return when (app.action) {
        Intent.ACTION_TRANSLATE -> intent.putExtra(Intent.EXTRA_TEXT, text)
        ACTION_DICTIONARY -> intent.putExtra(EXTRA_DICTIONARY_QUERY, text)
        else -> intent.setType("text/plain").putExtra(Intent.EXTRA_PROCESS_TEXT, text).putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
    }
}

/** A selection from the web reader, without the line breaks and indentation of the book's HTML source; null when nothing is left. */
fun singleLine(text: String?): String? = text?.replace(Regex("\\s+"), " ")?.trim()?.ifEmpty { null }
