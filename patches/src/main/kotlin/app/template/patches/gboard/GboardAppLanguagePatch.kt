package app.template.patches.gboard

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourcePatch
import org.w3c.dom.Document
import org.w3c.dom.Element

private const val APP_LANG_CLASS = "Lapp/template/extension/applanguage/AppLanguageRuntime"
private const val APP_LANG_ACTIVITY = "app.template.extension.applanguage.AppLanguageActivity"
private const val APP_LANG_ENTRY_KEY = "app_keyboard_language_entry"
private const val APP_LANG_ENTRY_TITLE = "App keyboard language"

// The "Patches" entry that jasonwu1994/Gboard-patches puts at the bottom of Gboard's settings.
private const val APP_LANG_PATCHES_ENTRY_KEY = "gboard_patches_entry"

private const val APP_LANG_ANDROID_NS = "http://schemas.android.com/apk/res/android"
private const val APP_LANG_HEADER_TAG =
    "com.google.android.libraries.inputmethod.settings.widget.HeaderPreference"
private const val APP_LANG_RATE_US_TAG =
    "com.google.android.libraries.inputmethod.rateus.RateUsPreference"
private const val APP_LANG_CATEGORY_TAG = "androidx.preference.PreferenceCategory"
private const val APP_LANG_FOOTER_TAG = "com.android.settingslib.widget.FooterPreference"
private const val QUERY_ALL_PACKAGES = "android.permission.QUERY_ALL_PACKAGES"

private val APP_LANG_SETTINGS_XML_PATHS = listOf("res/xml/settings.xml", "res/xml/settings_legacy.xml")

/** InputMethodService.onStartInputView(EditorInfo, boolean) of Gboard 18.8.3 (class "pki"). */
private object AppLanguageStartInputViewFingerprint : Fingerprint(
    definingClass = "Lpki;",
    name = "onStartInputView",
    returnType = "V",
    parameters = listOf("Landroid/view/inputmethod/EditorInfo;", "Z"),
)

/**
 * Resources of the patch (not selectable on its own): the settings screen activity, the permission
 * to list the installed apps, and the "App keyboard language" entry in Gboard's settings.
 */
internal val appLanguageResourcePatch = resourcePatch {
    finalize {
        var packageName = ""
        document("AndroidManifest.xml").use {
            packageName = it.documentElement.getAttribute("package")
            addAppLanguageManifest(it)
        }
        check(packageName.isNotBlank()) { "Could not read the package name from AndroidManifest.xml" }

        var edited = 0
        for (path in APP_LANG_SETTINGS_XML_PATHS) {
            try {
                document(path).use { addAppLanguageEntry(it, packageName) }
                edited++
            } catch (ignored: Exception) {
                // This Gboard build has no such settings file: the other one is enough.
            }
        }
        check(edited > 0) { "Could not find Gboard's settings XML to add the App keyboard language entry" }
    }
}

@Suppress("unused")
val perAppKeyboardLanguagePatch = patch(
    name = "Per-app keyboard language",
    description = "Adds an \"App keyboard language\" screen to Gboard settings: pick, for each " +
        "installed app, which of your Gboard languages the keyboard switches to when it opens " +
        "there (or Default to leave it). Apps set to Default get the previous language back.",
    default = false
) {
    compatibleWith(COMPATIBILITY_GBOARD)

    dependsOn(learnWordsExtensionPatch)
    dependsOn(appLanguageResourcePatch)

    execute {
        // p0 = the input service, p1 = EditorInfo (has the app's package name), p2 = restarting.
        AppLanguageStartInputViewFingerprint.method.addInstructions(
            0,
            "invoke-static/range {p0 .. p2}, $APP_LANG_CLASS;->onInputViewStarted(" +
                "Ljava/lang/Object;Landroid/view/inputmethod/EditorInfo;Z)V"
        )
    }
}

private fun addAppLanguageManifest(document: Document) {
    val root = document.documentElement
    val application = root.appLangChildren("application").firstOrNull()
        ?: error("Could not find the application element in AndroidManifest.xml")

    if (root.appLangChildren("uses-permission").none { it.appLangAttr("name") == QUERY_ALL_PACKAGES }) {
        val permission = document.createElement("uses-permission")
        permission.setAttributeNS(APP_LANG_ANDROID_NS, "android:name", QUERY_ALL_PACKAGES)
        root.appendChild(permission)
    }

    val activity = application.appLangChildren("activity")
        .firstOrNull { it.appLangAttr("name") == APP_LANG_ACTIVITY }
        ?: document.createElement("activity").also(application::appendChild)
    activity.setAttributeNS(APP_LANG_ANDROID_NS, "android:name", APP_LANG_ACTIVITY)
    // Only Gboard's settings open it, through an explicit intent.
    activity.setAttributeNS(APP_LANG_ANDROID_NS, "android:exported", "false")
    activity.setAttributeNS(
        APP_LANG_ANDROID_NS, "android:theme", "@android:style/Theme.DeviceDefault.DayNight"
    )
}

private fun addAppLanguageEntry(document: Document, packageName: String) {
    val root = document.documentElement
    val everything = root.appLangChildren().flatMap { child ->
        if (child.tagName == APP_LANG_CATEGORY_TAG) child.appLangChildren() else listOf(child)
    }

    val patchesEntry = everything.firstOrNull { it.appLangAttr("key") == APP_LANG_PATCHES_ENTRY_KEY }
    val iconValue = (patchesEntry ?: everything.firstOrNull { it.tagName == APP_LANG_RATE_US_TAG })
        ?.appLangAttr("icon")

    val entry = everything.firstOrNull { it.appLangAttr("key") == APP_LANG_ENTRY_KEY }
        ?.takeIf { it.tagName == APP_LANG_HEADER_TAG }
        ?: document.createElement(APP_LANG_HEADER_TAG)
    entry.parentNode?.removeChild(entry)

    entry.setAttributeNS(APP_LANG_ANDROID_NS, "android:persistent", "false")
    entry.setAttributeNS(APP_LANG_ANDROID_NS, "android:title", APP_LANG_ENTRY_TITLE)
    entry.setAttributeNS(APP_LANG_ANDROID_NS, "android:selectable", "true")
    entry.setAttributeNS(APP_LANG_ANDROID_NS, "android:key", APP_LANG_ENTRY_KEY)
    if (!iconValue.isNullOrBlank()) {
        entry.setAttributeNS(APP_LANG_ANDROID_NS, "android:icon", iconValue)
    }

    val intent = entry.appLangChildren("intent").firstOrNull()
        ?: document.createElement("intent").also(entry::appendChild)
    intent.setAttributeNS(APP_LANG_ANDROID_NS, "android:action", "android.intent.action.MAIN")
    intent.setAttributeNS(APP_LANG_ANDROID_NS, "android:targetPackage", packageName)
    intent.setAttributeNS(APP_LANG_ANDROID_NS, "android:targetClass", APP_LANG_ACTIVITY)

    // Right below "Patches" when it is already there, otherwise at the end of the last list.
    val patchesParent = patchesEntry?.parentNode
    val lastCategory = root.appLangChildren().lastOrNull { it.tagName == APP_LANG_CATEGORY_TAG }
    val footer = root.appLangChildren().firstOrNull { it.tagName == APP_LANG_FOOTER_TAG }
    when {
        patchesEntry != null && patchesParent != null ->
            patchesParent.insertBefore(entry, patchesEntry.nextSibling)
        lastCategory != null -> lastCategory.appendChild(entry)
        footer != null -> root.insertBefore(entry, footer)
        else -> root.appendChild(entry)
    }
}

private fun Element.appLangAttr(localName: String): String? {
    val namespaced = getAttributeNS(APP_LANG_ANDROID_NS, localName)
    if (namespaced.isNotBlank()) {
        return namespaced
    }
    return getAttribute("android:$localName").takeIf { it.isNotBlank() }
}

private fun Element.appLangChildren(tagName: String? = null): List<Element> {
    val result = ArrayList<Element>()
    for (i in 0 until childNodes.length) {
        val node = childNodes.item(i)
        if (node is Element && (tagName == null || node.tagName == tagName)) {
            result.add(node)
        }
    }
    return result
}
