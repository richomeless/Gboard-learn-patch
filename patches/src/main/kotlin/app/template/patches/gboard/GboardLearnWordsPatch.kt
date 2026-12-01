package app.template.patches.gboard

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.patch

private const val RUNTIME_CLASS = "Lapp/template/extension/learnwords/LearnWordsRuntime"

internal val COMPATIBILITY_GBOARD = Compatibility(
    name = "Gboard",
    packageName = "com.google.android.inputmethod.latin",
    apkFileType = ApkFileType.APK,
    appIconColor = 0x1A73E8,
    targets = listOf(
        AppTarget(version = "18.5.4.993608717-release-arm64-v8a")
    )
)

/*
 * Gboard's input service in 18.5.4 is the obfuscated class "phr". The three methods hooked
 * below are the framework callbacks of InputMethodService, so their names are not obfuscated;
 * only the class name is, which is why this patch is pinned to one Gboard version.
 * (Same targets the Simple Calculator patch of jasonwu1994/Gboard-patches uses.)
 */

/** InputMethodService.onStartInputView(EditorInfo, boolean): a new text field got the keyboard. */
private object OnStartInputViewFingerprint : Fingerprint(
    definingClass = "Lphr;",
    name = "onStartInputView",
    returnType = "V",
    parameters = listOf("Landroid/view/inputmethod/EditorInfo;", "Z"),
)

/** InputMethodService.onUpdateSelection(old start/end, new start/end, candidates start/end). */
private object OnUpdateSelectionFingerprint : Fingerprint(
    definingClass = "Lphr;",
    name = "onUpdateSelection",
    returnType = "V",
    parameters = listOf("I", "I", "I", "I", "I", "I"),
)

/** InputMethodService.onWindowHidden(): the keyboard went away. */
private object OnWindowHiddenFingerprint : Fingerprint(
    definingClass = "Lphr;",
    name = "onWindowHidden",
    returnType = "V",
    parameters = listOf(),
)

/** Merges the extension (Java code) into the app. Not selectable on its own (no name). */
internal val learnWordsExtensionPatch = bytecodePatch {
    extendWith("extensions/extension.mpe")
}

@Suppress("unused")
val learnTypedWordsPatch = patch(
    name = "Learn typed words",
    description = "Gboard remembers the words you type (Arabic and English), stores them only on " +
        "the phone, and suggests them from the first letters once you have typed a word twice.",
    default = true
) {
    compatibleWith(COMPATIBILITY_GBOARD)

    dependsOn(learnWordsExtensionPatch)

    execute {
        // New text field: remember its type (passwords etc. are skipped) and reset the state.
        // p0 = the input service, p1 = EditorInfo.
        OnStartInputViewFingerprint.method.addInstructions(
            0,
            "invoke-static/range {p0 .. p1}, $RUNTIME_CLASS;->onInputViewStarted(" +
                "Ljava/lang/Object;Landroid/view/inputmethod/EditorInfo;)V"
        )

        // Every cursor / text change: learn finished words and show matching ones.
        // p0 = the input service, p3 / p4 = new selection start / end.
        OnUpdateSelectionFingerprint.method.addInstructions(
            0,
            "invoke-static {p0, p3, p4}, $RUNTIME_CLASS;->onSelectionUpdated(" +
                "Ljava/lang/Object;II)V"
        )

        // Keyboard hidden: remove the suggestion bar.
        OnWindowHiddenFingerprint.method.addInstructions(
            0,
            "invoke-static {}, $RUNTIME_CLASS;->onInputWindowHidden()V"
        )
    }
}
