package app.keyboard.layout

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode

private val gboardCompatibility = Compatibility(
    name = "Gboard",
    packageName = "com.google.android.inputmethod.latin",
    targets = listOf(AppTarget(version = "18.5.4.993608717-release-arm64-v8a")),
)

/**
 * Only changes the arrangement and dimensions of the 26 native Latin letter keys.
 * It deliberately does not add settings, colors, effects, or custom key behavior.
 */
val gboardUniformLayoutPatch = bytecodePatch(
    name = "Uniform QFPZWG Keyboard Layout",
    description = "Applies qfpzwglduh / asryjneio / tcxvbkm with equal-width native letter keys.",
    default = true,
) {
    compatibleWith(gboardCompatibility)

    execute {
        extendWith("extensions/uniform-runtime/uniform-runtime.mpe")

        val keyboardLayout = Fingerprint(
            definingClass = "Lcom/google/android/libraries/inputmethod/widgets/SoftKeyboardView;",
            name = "onLayout",
            returnType = "V",
            parameters = listOf("Z", "I", "I", "I", "I"),
        )

        val method = keyboardLayout.method
        val instructions = method.implementation?.instructions
            ?: error("SoftKeyboardView.onLayout has no implementation")

        val returns = instructions.mapIndexedNotNull { index, instruction ->
            if (instruction.opcode == Opcode.RETURN_VOID) index else null
        }.asReversed()

        check(returns.isNotEmpty()) { "SoftKeyboardView.onLayout return point not found" }

        for (index in returns) {
            method.addInstructions(
                index,
                "invoke-static {p0}, Lapp/keyboard/layout/runtime/UniformLayoutRuntime;->afterLayout(Landroid/view/View;)V",
            )
        }
    }
}
