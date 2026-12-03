# Gboard QWERTY visual + action remap

Clean, single-purpose Morphe patch for Gboard
`18.5.4.993608717-release-arm64-v8a`.

## Behavior

The physical keyboard remains QWERTY. No `SoftKeyView` is detached, reordered,
resized, assigned new layout parameters, or moved to another row.

The patch captures the original native QWERTY `SoftKeyDef` objects and assigns
those definitions to the existing physical key slots. A native definition
contains both the displayed key label and the key's action data. Therefore the
key displays the target letter and its native touch behavior produces that
same letter.

Target labels in the unchanged physical slots:

```text
Physical QWERTY: qwertyuiop / asdfghjkl / zxcvbnm
Displayed + emitted: qfpzwglduh / asryjneio / tcxvbkm
```

Examples:
- The second physical slot remains in the original W position, but receives
  F's native definition. It displays F and its native action produces F.
- The third physical slot remains in the original E position, but receives
  P's native definition. It displays P and its native action produces P.

This replaces the native key model; it does not draw substitute letters over
the old labels and does not inject text directly into the app.

## Safety checks

The runtime applies only when it detects all original QWERTY letters in the
expected 10/9/7 rows. Numeric/symbol pages, incomplete keyboards, and other
layouts are ignored. It verifies the native `SoftKeyDef` field and
`SoftKeyView` setter before changing anything. If an update fails, it attempts
to restore the original definitions.

## Target and installation

- Package: `com.google.android.inputmethod.latin`
- Version: `18.5.4.993608717-release-arm64-v8a`
- Build/apply using the original, unmodified Gboard 18.5.4 APK/XAPK.
- Do not build on top of an APK that still contains a previous key-position
  reordering patch. This project contains only the slot-preserving remap.

CI success confirms compilation and packaging, not physical-device behavior.
The final touch and visual result still needs testing on the target phone.
