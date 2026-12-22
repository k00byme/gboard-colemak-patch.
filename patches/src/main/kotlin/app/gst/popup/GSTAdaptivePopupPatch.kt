package app.gst.popup

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode

private val gameScreenTranslateCompatibility = Compatibility(
    name = "Game Screen Translate",
    packageName = "com.niven.game",
    targets = listOf(AppTarget(version = "2.1.4")),
)

/**
 * Makes the translation card adapt to the OCR block color, stay outside the
 * detected text rectangle, and remain vertically draggable by the user.
 */
val gstAdaptivePopupPatch = bytecodePatch(
    name = "Adaptive Translation Popup",
    description = "Adaptive CardView color, non-overlapping placement, and manual vertical repositioning.",
    default = true,
) {
    compatibleWith(gameScreenTranslateCompatibility)
    extendWith("extensions/game-screen-translate/game-screen-translate.mpe")

    execute {
        val showPopup = Fingerprint(
            definingClass = "Lcom/niven/game/widget/floating/FloatResult;",
            name = "showPopup",
            returnType = "V",
            parameters = listOf("Lcom/niven/game/data/vo/translate/AITextBlock;"),
        )

        val method = showPopup.method
        val instructions = method.implementation?.instructions?.toList()
            ?: error("FloatResult.showPopup(AITextBlock) has no implementation")
        val returnIndex = instructions.indexOfLast { it.opcode == Opcode.RETURN_VOID }
        check(returnIndex >= 0) { "FloatResult.showPopup return point not found" }

        // Object/Object keeps the injected call verifier-safe against the
        // app's custom FloatResult superclass and obfuscated app view types.
        method.addInstructions(
            returnIndex,
            "invoke-static {p0, p1}, Lapp/gst/morphe/runtime/GSTPopupRuntime;->apply(Ljava/lang/Object;Ljava/lang/Object;)V",
        )
    }
}
