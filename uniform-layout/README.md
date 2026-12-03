# Gboard QWERTY Visual Remap

This patch does not move, resize, remove, or rebuild any keyboard view.

It keeps the native QWERTY physical rows and changes only the first visible label in each native letter key's `SoftKeyDef` metadata:

| Native QWERTY position | Visible label |
|---|---|
| `qwertyuiop` | `qfpzwglduh` |
| `asdfghjkl` | `asryjneio` |
| `zxcvbnm` | `tcxvbkm` |

The original `SoftKeyDef` action list is passed unchanged to the replacement metadata object. Therefore, pressing a key still commits the character assigned to its original physical QWERTY position. Long-press and other actions are retained as well.

Target: Gboard `18.5.4.993608717-release-arm64-v8a`.

The runtime hooks the native `SoftKeyView.s(SoftKeyDef, long)` binding method. It does not hook keyboard layout, row containers, widths, margins, or touch handling.
