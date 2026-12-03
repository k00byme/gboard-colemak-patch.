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
 * Keeps every native QWERTY key in its original physical slot.
 *
 * Only the visible primary label is remapped. The original SoftKeyDef action
 * definitions are copied unchanged, so pressing a visually remapped key still
 * commits the character assigned to its original QWERTY position.
 */
val gboardVisualLayoutPatch = bytecodePatch(
    name = "QWERTY Position-Preserved Visual Layout",
    description = "Changes only the visible letter labels to qfpzwglduh / asryjneio / tcxvbkm; native QWERTY positions and key actions remain unchanged.",
    default = true,
) {
    compatibleWith(gboardCompatibility)
    extendWith("extensions/uniform-runtime/visual-runtime.mpe")

    execute {
        val softKeyBind = Fingerprint(
            definingClass = "Lcom/google/android/libraries/inputmethod/widgets/SoftKeyView;",
            name = "s",
            returnType = "Z",
            parameters = listOf(
                "Lcom/google/android/libraries/inputmethod/metadata/SoftKeyDef;",
                "J",
            ),
        )

        val method = softKeyBind.method
        check(method.implementation != null) {
            "SoftKeyView.setSoftKeyDef has no implementation"
        }

        method.addInstructions(
            0,
            """
                invoke-static {p1}, Lapp/keyboard/layout/runtime/GboardVisualKeyRuntime;->remapIncomingMetadata(Ljava/lang/Object;)Ljava/lang/Object;
                move-result-object p1
                check-cast p1, Lcom/google/android/libraries/inputmethod/metadata/SoftKeyDef;
            """.trimIndent(),
        )
    }
}
