package app.template.patches.gboard

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourcePatch
import org.w3c.dom.Document
import org.w3c.dom.Element

private const val MIC_CLASS = "Lapp/template/extension/micunblock/MicUnblockRuntime"

private const val ANDROID_NS_MIC = "http://schemas.android.com/apk/res/android"
private const val SHIZUKU_PROVIDER_CLASS = "rikka.shizuku.ShizukuProvider"
private const val SHIZUKU_PERMISSION = "moe.shizuku.manager.permission.API_V23"

// "Mic log" screen: view / copy / share / clear the diagnostic log from Gboard's settings.
private const val MICLOG_ACTIVITY_CLASS = "app.template.extension.micunblock.MicLogActivity"
private const val MICLOG_ENTRY_KEY = "mic_log_entry"
private const val MICLOG_ENTRY_TITLE = "Mic log"
// The "Patches" entry that jasonwu1994/Gboard-patches puts at the bottom of Gboard's settings.
private const val MICLOG_PATCHES_ENTRY_KEY = "gboard_patches_entry"
private const val MICLOG_HEADER_PREFERENCE_TAG =
    "com.google.android.libraries.inputmethod.settings.widget.HeaderPreference"
private const val MICLOG_RATE_US_PREFERENCE_TAG =
    "com.google.android.libraries.inputmethod.rateus.RateUsPreference"
private const val MICLOG_CATEGORY_TAG = "androidx.preference.PreferenceCategory"
private const val MICLOG_FOOTER_TAG = "com.android.settingslib.widget.FooterPreference"

/** The new and the legacy Gboard settings home page. */
private val MICLOG_SETTINGS_XML_PATHS = listOf("res/xml/settings.xml", "res/xml/settings_legacy.xml")

/*
 * Gboard 18.8.3 (obfuscated names, so this patch is pinned to that version like the others).
 *
 * iqp.g(ojj): handler of Gboard's key events for voice typing. The key code is
 *   ojj.b[0].c  (-10042 = LAUNCH_VOICE_IME, -10066 = STOP_VOICE_IME, see the log strings in g()).
 * isz.run(): the "Dictating state changed: dictating=%s" callback of NgaExtension.
 */
private object VoiceKeyHandlerFingerprint : Fingerprint(
    definingClass = "Liqp;",
    name = "g",
    returnType = "Z",
    parameters = listOf("Lojj;"),
)

private object DictatingStateFingerprint : Fingerprint(
    definingClass = "Lisz;",
    name = "run",
    returnType = "V",
    parameters = listOf(),
)

/**
 * InputMethodService.onStartInputView(EditorInfo, boolean) of Gboard's input service. Used only to
 * start the watcher of Rambler's activation log lines (Rambler skips the two hooks above), and to
 * hand the service (a Context) to the runtime so it knows where to keep its log file.
 */
private object MicStartInputViewFingerprint : Fingerprint(
    definingClass = "Lpki;",
    name = "onStartInputView",
    returnType = "V",
    parameters = listOf("Landroid/view/inputmethod/EditorInfo;", "Z"),
)

/**
 * Shizuku hands its binder to an app through a ContentProvider declared in the app's manifest, and
 * apps that use it declare the API_V23 permission so the Shizuku app lists them. The same patch
 * also declares the "Mic log" screen and adds its entry to Gboard's settings. Not selectable.
 */
internal val micUnblockManifestPatch = resourcePatch {
    finalize {
        var packageName = ""
        document("AndroidManifest.xml").use {
            packageName = it.documentElement.getAttribute("package")
            addShizukuToManifest(it, packageName)
            addMicLogActivity(it)
        }
        check(packageName.isNotBlank()) { "Could not read the package name from AndroidManifest.xml" }

        var edited = 0
        for (path in MICLOG_SETTINGS_XML_PATHS) {
            try {
                document(path).use { addMicLogSettingsEntry(it, packageName) }
                edited++
            } catch (ignored: Exception) {
                // This Gboard build has no such settings file: the other one is enough.
            }
        }
        check(edited > 0) { "Could not find Gboard's settings XML to add the Mic log entry" }
    }
}

@Suppress("unused")
val autoUnblockMicPatch = patch(
    name = "Auto unblock microphone",
    description = "When you tap Gboard's voice typing key, unblocks the microphone through Shizuku " +
        "(cmd sensor_privacy) and blocks it again when voice typing ends. Needs Shizuku running " +
        "and Gboard allowed in Shizuku. Adds a \"Mic log\" entry to Gboard settings to copy the " +
        "diagnostic log.",
    default = false
) {
    compatibleWith(COMPATIBILITY_GBOARD)

    dependsOn(learnWordsExtensionPatch)
    dependsOn(micUnblockManifestPatch)

    execute {
        // p0 = the input service (a Context): tells the runtime where to keep its log file.
        MicStartInputViewFingerprint.method.addInstructions(
            0,
            "invoke-static {p0}, $MIC_CLASS;->start(Landroid/content/Context;)V"
        )

        // p1 = the key event (register v25, too high for iget-object, so copy it to v0 first).
        // v0 / v1 are free at method entry.
        VoiceKeyHandlerFingerprint.method.addInstructions(
            0,
            "move-object/from16 v0, p1\n" +
                "iget-object v0, v0, Lojj;->b:[Lqey;\n" +
                "const/4 v1, 0x0\n" +
                "aget-object v0, v0, v1\n" +
                "iget v0, v0, Lqey;->c:I\n" +
                "invoke-static {v0}, $MIC_CLASS;->onVoiceKey(I)V"
        )

        // Same first lines as the original method: read the "dictating" flag, then report it.
        // p0 = this runnable; v0..v2 are free at method entry.
        DictatingStateFingerprint.method.addInstructionsWithLabels(
            0,
            "move-object/from16 v0, p0\n" +
                "iget-object v0, v0, Lisz;->b:Lkxk;\n" +
                "iget v1, v0, Lkxk;->b:I\n" +
                "const/4 v2, 0x3\n" +
                "if-ne v1, v2, :mic_default\n" +
                "iget-object v0, v0, Lkxk;->c:Ljava/lang/Object;\n" +
                "check-cast v0, Lkxx;\n" +
                "goto :mic_read\n" +
                ":mic_default\n" +
                "sget-object v0, Lkxx;->a:Lkxx;\n" +
                ":mic_read\n" +
                "iget-boolean v0, v0, Lkxx;->b:Z\n" +
                "invoke-static {v0}, $MIC_CLASS;->onDictating(Z)V"
        )
    }
}

private fun addShizukuToManifest(document: Document, packageName: String) {
    val root = document.documentElement
    val application = root.childElements("application").firstOrNull()
        ?: error("Could not find the application element in AndroidManifest.xml")

    if (root.childElements("uses-permission").none { it.androidName() == SHIZUKU_PERMISSION }) {
        val permission = document.createElement("uses-permission")
        permission.setAttributeNS(ANDROID_NS_MIC, "android:name", SHIZUKU_PERMISSION)
        root.appendChild(permission)
    }

    val provider = application.childElements("provider")
        .firstOrNull { it.androidName() == SHIZUKU_PROVIDER_CLASS }
        ?: document.createElement("provider").also(application::appendChild)
    provider.setAttributeNS(ANDROID_NS_MIC, "android:name", SHIZUKU_PROVIDER_CLASS)
    provider.setAttributeNS(ANDROID_NS_MIC, "android:authorities", "$packageName.shizuku")
    provider.setAttributeNS(ANDROID_NS_MIC, "android:enabled", "true")
    provider.setAttributeNS(ANDROID_NS_MIC, "android:exported", "true")
    provider.setAttributeNS(ANDROID_NS_MIC, "android:multiprocess", "false")
    provider.setAttributeNS(ANDROID_NS_MIC, "android:permission", "android.permission.INTERACT_ACROSS_USERS_FULL")
}

private fun addMicLogActivity(document: Document) {
    val application = document.documentElement.childElements("application").firstOrNull()
        ?: error("Could not find the application element in AndroidManifest.xml")

    val activity = application.childElements("activity").firstOrNull {
        it.androidName() == MICLOG_ACTIVITY_CLASS
    } ?: document.createElement("activity").also(application::appendChild)

    activity.setAttributeNS(ANDROID_NS_MIC, "android:name", MICLOG_ACTIVITY_CLASS)
    // Only Gboard's own settings open it, through an explicit intent.
    activity.setAttributeNS(ANDROID_NS_MIC, "android:exported", "false")
}

private fun addMicLogSettingsEntry(document: Document, packageName: String) {
    val root = document.documentElement
    val everything = root.micElementChildren().flatMap { child ->
        if (child.tagName == MICLOG_CATEGORY_TAG) child.micElementChildren() else listOf(child)
    }

    val patchesEntry = everything.firstOrNull { it.androidName("key") == MICLOG_PATCHES_ENTRY_KEY }
    val iconValue = (patchesEntry ?: everything.firstOrNull { it.tagName == MICLOG_RATE_US_PREFERENCE_TAG })
        ?.androidName("icon")

    val entry = everything.firstOrNull { it.androidName("key") == MICLOG_ENTRY_KEY }
        ?.takeIf { it.tagName == MICLOG_HEADER_PREFERENCE_TAG }
        ?: document.createElement(MICLOG_HEADER_PREFERENCE_TAG)
    entry.parentNode?.removeChild(entry)

    entry.setAttributeNS(ANDROID_NS_MIC, "android:persistent", "false")
    entry.setAttributeNS(ANDROID_NS_MIC, "android:title", MICLOG_ENTRY_TITLE)
    entry.setAttributeNS(ANDROID_NS_MIC, "android:selectable", "true")
    entry.setAttributeNS(ANDROID_NS_MIC, "android:key", MICLOG_ENTRY_KEY)
    if (!iconValue.isNullOrBlank()) {
        entry.setAttributeNS(ANDROID_NS_MIC, "android:icon", iconValue)
    }

    // Explicit intent (target package and class), like the "Patches" entry: Gboard's settings page
    // does not resolve a plain action-only intent.
    val intent = entry.micElementChildren("intent").firstOrNull()
        ?: document.createElement("intent").also(entry::appendChild)
    intent.setAttributeNS(ANDROID_NS_MIC, "android:action", "android.intent.action.MAIN")
    intent.setAttributeNS(ANDROID_NS_MIC, "android:targetPackage", packageName)
    intent.setAttributeNS(ANDROID_NS_MIC, "android:targetClass", MICLOG_ACTIVITY_CLASS)

    // Right below "Patches" when it is already there, otherwise at the end of the last list.
    val patchesParent = patchesEntry?.parentNode
    val lastCategory = root.micElementChildren().lastOrNull { it.tagName == MICLOG_CATEGORY_TAG }
    val footer = root.micElementChildren().firstOrNull { it.tagName == MICLOG_FOOTER_TAG }
    when {
        patchesEntry != null && patchesParent != null ->
            patchesParent.insertBefore(entry, patchesEntry.nextSibling)
        lastCategory != null -> lastCategory.appendChild(entry)
        footer != null -> root.insertBefore(entry, footer)
        else -> root.appendChild(entry)
    }
}

private fun Element.androidName(attribute: String = "name"): String? {
    val namespaced = getAttributeNS(ANDROID_NS_MIC, attribute)
    if (namespaced.isNotBlank()) {
        return namespaced
    }
    return getAttribute("android:$attribute").takeIf { it.isNotBlank() }
}

private fun Element.childElements(tagName: String): List<Element> = micElementChildren(tagName)

private fun Element.micElementChildren(tagName: String? = null): List<Element> {
    val result = ArrayList<Element>()
    for (i in 0 until childNodes.length) {
        val node = childNodes.item(i)
        if (node is Element && (tagName == null || node.tagName == tagName)) {
            result.add(node)
        }
    }
    return result
}
