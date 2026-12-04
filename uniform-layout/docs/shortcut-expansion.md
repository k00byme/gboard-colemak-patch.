# Portuguese shortcut expansion

The optional shortcut-expansion runtime is shipped together with the tested Gboard key-layout remap.

## Location in Gboard

Open **Gboard Settings → Text correction → Custom shortcuts**.

The **Enable automatic expansion** switch is enabled by default. The **Manage shortcuts** entry opens a multiline editor.

## Defaults

- `vc = você`
- `dnv = de novo`

Rules are case-insensitive. The expansion's first character follows sentence context: uppercase after the start of a sentence or terminal punctuation, lowercase elsewhere.

## Custom rules

Use one rule per line:

```text
vc = você
dnv = de novo
tb = também
pq = porque
```

A shortcut contains letters and digits. Up to 200 rules are accepted. Empty lines and lines beginning with `#` are ignored.

Expansion is performed when a trailing space or one of the punctuation marks `,`, `.`, `!`, or `?` is committed. A space-triggered expansion keeps its trailing space. A punctuation-triggered expansion keeps the punctuation directly after the expanded phrase and does not append a space. While the shortcut editor is open, expansion is suspended so the rules can be edited safely.


Build checkpoint: final shortcut-expansion runtime validation.
