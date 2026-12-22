# Game Screen Translate — Adaptive Translation Popup

Morphe patch target:

- Package: `com.niven.game`
- Version: `2.1.4`
- APK analyzed: Game Screen Translate v2.1.4 (Premium)
- Patch: `Adaptive Translation Popup`

## Changes

The patch hooks the native `FloatResult.showPopup(AITextBlock)` method after it fills the original and translated text.

It then:

1. Reads `AITextBlock.getBackgroundColor()` and applies that detected OCR background color to the native `cardPopup`.
2. Chooses a dark or light text color using the perceived luminance of that detected background.
3. Reads `AITextBlock.getRect()` and anchors the card close to the selected OCR rectangle. It prefers the space immediately above the selection and falls below it when the top edge does not have enough room.
4. Clamps the card inside the available popup area.
5. Leaves the app's OCR, translation request, text content, and existing overlay permission flow unchanged.

## Important implementation detail

The manual popup window's current `FloatResult.flags()` returns `768` (`0x300`); it does not contain `FLAG_NOT_TOUCHABLE`. The popup's centered position is caused by the view layout, not by a touch-lock flag. This patch fixes the card position directly rather than removing unrelated window flags that could cause the overlay to swallow game touches.

## Install

Build the repository's Morphe bundle and select **Adaptive Translation Popup** when patching Game Screen Translate 2.1.4. The patch is version-specific. A different app version needs a new fingerprint check first.

## Validation status

The target package, version, class, method signature, OCR background getter, and OCR rectangle getter were verified against the supplied APK. A successful Morphe build confirms patch compilation; runtime positioning and color behavior still need an on-device test.
