# 2026-12-01 — Proposal A's accent

Proposal A was approved on 2026-11-30 with a teal accent (`A1-Hoy.dc.html`, the original). The
maintainer kept the layout but asked for another accent: green, blue and orange are already taken by
his other products, so the app's colour must be a hue none of them uses.

Sequence:
1. The brand files of every other product were read and their hues listed; two hue ranges were free
   (yellow-green around 45–165°, and violet-purple around 260–325°).
2. Three candidates were drawn on the Today screen and shown on the design canvas, each checked for
   WCAG AA (white text on the accent, the accent on paper, dark accent on the soft tint):
   - `A1-Hoy-Berenjena.dc.html` — aubergine `#5B2B66` (289°), the farthest from every other product.
   - `A1-Hoy-Olivo.dc.html` — olive `#5A6219` (67°), a free hue that may read as green from afar.
   - `A1-Hoy-Tabaco.dc.html` — tobacco `#6E4A2E` (26°), brown but close to the orange family.
3. The maintainer chose aubergine. It shipped in 0.4.1 (`android/.../ui/Theme.kt`).

The `.dc.html` files are the canvas artboards as shown; they render in the design canvas, not in a
plain browser.
