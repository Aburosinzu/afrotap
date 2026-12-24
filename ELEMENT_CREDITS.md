# Element credits — Round 7 (R7-1/R7-2)

## Sounds — Kenney (CC0 1.0, no attribution required, credited anyway)
Source packs from https://kenney.nl (kenney.nl direct download was 403 from the
build machine; files fetched from the CC0 mirror index
github.com/Mcamento8/open-game-sfx-index, which redistributes the unmodified
Kenney OGGs; licence CC0-1.0 per pack). In `app/src/main/res/raw/`:
- sfx_tap = Interface Sounds `select_001.ogg`
- sfx_button = Interface Sounds `click_001.ogg`
- sfx_equip = Interface Sounds `confirmation_001.ogg`
- sfx_land = Interface Sounds `confirmation_002.ogg`
- sfx_error = Interface Sounds `error_001.ogg`
- sfx_swipe = Interface Sounds `scroll_001.ogg`, tempo-sped to ~0.25s (R8-2)
- sfx_back = Interface Sounds `back_001.ogg`
- sfx_toggle = UI Audio `switch1.ogg`
- sfx_tick = Casino Audio `chips-collide-1.ogg`
- sfx_unlock = Music Jingles `jingles_STEEL07.ogg`
- sfx_fanfare = Music Jingles `jingles_SAX07.ogg`
- sfx_star = Digital Audio `pepSound1.ogg`

## Particles — Kenney Particle Pack (CC0 1.0)
https://kenney.nl/assets/particle-pack (fetched via github.com/Calinou/kenney-particle-pack,
CC0). Sprites downscaled 512->192px, tinted at draw time:
particle_star (star_01), particle_spark (spark_01), particle_flare (flare_01),
particle_magic (magic_01), particle_circle (circle_01), particle_light (light_01).

## Textures — ambientCG (CC0 1.0)
https://ambientcg.com — base-colour maps only, 1K JPG downscaled to 512px:
- tex_wood.jpg = Wood095_1K-JPG_Color.jpg
- tex_marble.jpg = Marble016_1K-JPG_Color.jpg
- tex_foil.jpg = Foil002_1K-JPG_Color.jpg

## Font — Agu Display (SIL OFL 1.1)
By Seun Badejo, https://github.com/theseunbadejo/Agu-Display via Google Fonts
(github.com/google/fonts ofl/agudisplay). Variable font instanced at MORF=0
(Uzo) to `res/font/agu_display.ttf`. Licence: AGU_DISPLAY_OFL.txt.
Digits/punctuation present; no star/note glyphs (icons/Archivo cover those).


## Icons — game-icons.net (CC BY 3.0)
See ICON_CREDITS.md. R7-7: favourite heart is now delapouite/heart-beats.

## Font — Monoton (SIL OFL 1.1)
By Vernon Adams, via Google Fonts (github.com/google/fonts, ofl/monoton).
Used for share poster headlines. Licence ships in assets/monoton_ofl.txt.

## Deep analysis — Spleeter (MIT) + ONNX Runtime (MIT)
Vocal separation model: Spleeter pretrained vocals model by Deezer
(github.com/deezer/spleeter, MIT code + pretrained models), sherpa-onnx
export, re-quantized weight-only int8 with fp32 compute for AfroTap
(9,883,712 bytes, SHA-256 8022e292...ecaf5c; stems >=0.9995 correlated
with the fp16 original on test songs). Bundled gzipped in
assets/deep/, unpacked on opt-in. Inference: ONNX Runtime Android
1.22.0 (Microsoft, MIT), arm64.
