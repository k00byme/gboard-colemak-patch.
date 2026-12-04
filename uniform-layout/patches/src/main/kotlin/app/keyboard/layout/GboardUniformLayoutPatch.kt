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
 * Layout patch only.
 *
 * It remaps the complete native key-state objects while preserving the
 * physical QWERTY key slots. Shortcut expansion is a separate Morphe patch
 * in the same MPP, so either feature can be enabled or disabled independently.
 */
val gboardSourceKeyMappingRemapPatch = bytecodePatch(
    name = "QWERTY Source Key-Mapping Remap",
    description = "Changes the native letter mapping to qfpzwglduh / asryjneio / tcxvbkm while preserving physical key positions.",
    default = true,
) {
    compatibleWith(gboardCompatibility)
    extendWith("extensions/uniform-runtime/uniform-runtime.mpe")

    execute {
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
    }
}

/**
 * Shortcut expansion patch only.
 *
 * Hooks the final Android InputConnection.commitText gateway and the
 * Text correction PreferenceScreen. This patch does not modify the keyboard
 * mapping or key views.
 */
val gboardShortcutExpansionPatch = bytecodePatch(
    name = "Portuguese Shortcut Expansion",
    description = "Expands configurable abbreviations such as vc → você and dnv → de novo when space or punctuation is typed.",
    default = true,
) {
    compatibleWith(gboardCompatibility)
    extendWith("extensions/uniform-runtime/uniform-runtime.mpe")

    execute {
        // Native InputConnection.commitText gateway. The runtime receives
        // the actual editor connection so it can read and delete the exact
        // shortcut immediately before the cursor.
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

        // Add controls to Gboard > Text correction after its preferences
        // have been loaded. This hook is isolated from the layout patch.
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
