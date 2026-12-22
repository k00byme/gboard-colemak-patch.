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
 * Applies the OCR block's detected background color to the translation card and
 * positions the card relative to that block instead of leaving it centered.
 */
val gstAdaptivePopupPatch = bytecodePatch(
    name = "Adaptive Translation Popup",
    description = "Matches the translation card to the selected text background and anchors it beside the selected OCR area.",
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

        method.addInstructions(
            returnIndex,
            "invoke-static {p0, p1}, Lapp/gst/morphe/runtime/GSTPopupRuntime;->apply(Landroid/view/View;Ljava/lang/Object;)V",
        )
    }
}
