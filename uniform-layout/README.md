# Gboard Uniform Layout

Single-purpose Morphe patch for the supplied Gboard build.

## Exact keyboard order

```text
qfpzwglduh
asryjneio
tcxvbkm
```

## Scope

- Reorders the existing 26 native Latin letter-key views.
- Uses equal layout weight for every letter in a row.
- Standardizes the horizontal margins within each letter row.
- Verifies measured key widths after layout.
- Falls back to a calculated fixed width if weighted measurement is not uniform.
- Preserves native key views, key actions, and non-letter keys.

It does not add UI, colors, themes, key effects, sounds, custom keys, or settings.

## Target

- Package: `com.google.android.inputmethod.latin`
- Version: `18.5.4.993608717-release-arm64-v8a`
- Morphe bundle built with the repository's pinned Morphe Patcher dependency.

## Verification boundary

CI compilation confirms that the patch bundle builds. Visual uniformity, touch behavior, and compatibility still require testing on the target phone.
## Runtime extension registration

The runtime DEX is registered at patch-configuration scope before its injected `afterLayout` call is added. The generated Morphe patch must include and merge `uniform-runtime.mpe`; a missing runtime class at host startup makes the keyboard unusable.
