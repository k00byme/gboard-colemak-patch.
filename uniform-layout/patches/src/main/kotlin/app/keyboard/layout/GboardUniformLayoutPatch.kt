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
 * Leaves every native QWERTY key view in its original physical slot.
 * It swaps native SoftKeyDef models so each displayed letter keeps its native action.
 */
val gboardQwertyVisualActionRemapPatch = bytecodePatch(
    name = "QWERTY Slot-Preserving Visual and Action Remap",
    description = "Preserves QWERTY positions and remaps native glyphs and key actions to qfpzwglduh / asryjneio / tcxvbkm.",
    default = true,
) {
    compatibleWith(gboardCompatibility)
    extendWith("extensions/uniform-runtime/uniform-runtime.mpe")

    execute {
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
