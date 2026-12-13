package app.template.patches.gboard

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.patch

private const val TERMUX_CLASS = "Lapp/template/extension/termuxenglish/TermuxEnglishRuntime"

/**
 * InputMethodService.onStartInputView(EditorInfo, boolean) of Gboard's input service (Gboard
 * 18.8.3, obfuscated class "pki"; same hook point the other patches in this repo use).
 */
private object TermuxStartInputViewFingerprint : Fingerprint(
    definingClass = "Lpki;",
    name = "onStartInputView",
    returnType = "V",
    parameters = listOf("Landroid/view/inputmethod/EditorInfo;", "Z"),
)

@Suppress("unused")
val termuxEnglishKeyboardPatch = patch(
    name = "English keyboard in Termux",
    description = "When the keyboard opens in Termux, Gboard switches to its English keyboard " +
        "automatically (the English language must be enabled in Gboard's languages).",
    default = false
) {
    compatibleWith(COMPATIBILITY_GBOARD)

    dependsOn(learnWordsExtensionPatch)

    execute {
        // p0 = the input service, p1 = EditorInfo (has the app's package name), p2 = restarting.
        TermuxStartInputViewFingerprint.method.addInstructions(
            0,
            "invoke-static/range {p0 .. p2}, $TERMUX_CLASS;->onInputViewStarted(" +
                "Ljava/lang/Object;Landroid/view/inputmethod/EditorInfo;Z)V"
        )
    }
}
