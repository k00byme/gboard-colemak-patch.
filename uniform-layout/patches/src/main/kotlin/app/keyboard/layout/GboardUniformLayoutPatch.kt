package app.keyboard.layout

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.bytecodePatch

private val gboardCompatibility = Compatibility(
    name = "Gboard",
    packageName = "com.google.android.inputmethod.latin",
    targets = listOf(AppTarget(version = "18.5.4.993608717-release-arm64-v8a")),
)

/**
 * Remaps the source KeyMappingDef entries before the first frame is drawn.
 *
 * The patch does not intercept SoftKeyView setters and does not cache a
 * particular lowercase/uppercase SoftKeyDef. It swaps the full state mapping
 * per physical key slot so Gboard continues to resolve Shift and auto-capitalization.
 */
val gboardSourceKeyMappingRemapPatch = bytecodePatch(
    name = "Gboard Layout Remap + Shortcut Expansion",
    description = "Preserves the remapped physical layout and adds configurable Portuguese abbreviation expansion on space.",
    default = true,
) {
    compatibleWith(gboardCompatibility)
    extendWith("extensions/uniform-runtime/uniform-runtime.mpe")

    execute {
        // SoftKeyViewsMapper.updateSoftKeyViews(long). The mapper owns the
        // KeyMappingDef and receives the active state before updating views.
        // The runtime registers a one-shot pre-draw transform on its root view.
        val updateSoftKeyViews = Fingerprint(
            definingClass = "Lpmz;",
            name = "f",
            returnType = "V",
            parameters = listOf("J"),
        )

        val method = updateSoftKeyViews.method
        check(method.implementation != null) {
            "SoftKeyViewsMapper.updateSoftKeyViews has no implementation"
        }

        method.addInstructions(
            0,
            "invoke-static {p0}, Lapp/keyboard/layout/runtime/UniformLayoutRuntime;->onMapperStateUpdate(Ljava/lang/Object;)V",
        )

        // Intercept the commitText path only to expand an exact trailing space.
        // The runtime returns the original CharSequence for every other input.
        val commitText = Fingerprint(
            definingClass = "Loxx;",
            name = "t",
            returnType = "V",
            parameters = listOf("Ljava/lang/CharSequence;", "I"),
        )
        check(commitText.method.implementation != null) {
            "Gboard commitText wrapper has no implementation"
        }
        commitText.method.addInstructions(
            0,
            """
                invoke-static {p0, p1}, Lapp/keyboard/layout/runtime/ShortcutExpansionRuntime;->expandBeforeCommit(Ljava/lang/Object;Ljava/lang/CharSequence;)Ljava/lang/CharSequence;
                move-result-object p1
            """.trimIndent(),
        )

        // Native InputConnection.commitText gateway. This method receives the
        // real editor connection and is the final point before Android inserts
        // the text, so the runtime can query getTextBeforeCursor directly.
        val nativeCommitText = Fingerprint(
            definingClass = "Lpdd;",
            name = "f",
            returnType = "V",
            parameters = listOf(
                "Landroid/view/inputmethod/InputConnection;",
                "Ljava/lang/CharSequence;",
                "I",
            ),
        )
        check(nativeCommitText.method.implementation != null) {
            "InputConnectionUtil.commitText has no implementation"
        }
        nativeCommitText.method.addInstructions(
            0,
            """
                invoke-static {p0, p1}, Lapp/keyboard/layout/runtime/ShortcutExpansionRuntime;->expandBeforeCommit(Ljava/lang/Object;Ljava/lang/CharSequence;)Ljava/lang/CharSequence;
                move-result-object p1
            """.trimIndent(),
        )

        // CommonPreferenceFragment.az receives the actual PreferenceScreen after
        // the settings XML has been loaded. Restrict the runtime insertion to
        // AutoCorrectionSettingsFragment so the category appears under Text correction.
        val preferenceScreenReady = Fingerprint(
            definingClass = "Lcom/google/android/libraries/inputmethod/preferencewidgets/CommonPreferenceFragment;",
            name = "az",
            returnType = "V",
            parameters = listOf("Landroidx/preference/PreferenceScreen;"),
        )
        check(preferenceScreenReady.method.implementation != null) {
            "CommonPreferenceFragment preference-screen callback has no implementation"
        }
        preferenceScreenReady.method.addInstructions(
            0,
            """
                invoke-static {p0, p1}, Lapp/keyboard/layout/runtime/ShortcutExpansionRuntime;->attachSettingsPreference(Ljava/lang/Object;Ljava/lang/Object;)V
            """.trimIndent(),
        )
    }
}
