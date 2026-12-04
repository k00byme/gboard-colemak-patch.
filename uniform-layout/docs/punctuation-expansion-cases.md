# Shortcut expansion regression cases

Target: Gboard 18.5.4.993608717-release-arm64-v8a.

These are the expected commit-boundary results for an abbreviation rule `vc = você`.
Case is adjusted from the sentence context as before.

| Text before cursor | Incoming commit | Expected inserted text |
| --- | --- | --- |
| `vc` at sentence start | ` ` | `Você ` |
| `vc` mid-sentence | ` ` | `você ` |
| `vc` at sentence start | `.` | `Você.` |
| `vc` mid-sentence | `,` | `você,` |
| `vc` at sentence start | `!` | `Você!` |
| `vc` at sentence start | `?` | `Você?` |
| empty before-cursor text; incoming commit contains `vc,` | `vc,` | `Você,` |
| empty before-cursor text; incoming commit contains `vc?` | `vc?` | `Você?` |
| `vc` at sentence start | `. ` in one commit | `Você.` |

The original space separator continues to produce one trailing space. Punctuation separators are preserved immediately after the expansion and must not add a space.
