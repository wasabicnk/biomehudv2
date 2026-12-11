# Biome HUD (client-side) - Fabric 26.3

Repo layout: skin.png (your skin, 64x64), tools/gen_art.py (generates the biome pixel-art at build time),
src/main/java/com/example/biomehud/BiomeHud.java, src/main/resources/fabric.mod.json, gradle files, .github/workflows/build.yml

Build: push to GitHub -> Actions -> artifact "biomehud-jar".  Local: python tools/gen_art.py src/main/resources/assets/biomehud/textures/gui skin.png ;
copy skin.png to src/main/resources/assets/biomehud/textures/gui/skin.png ; gradle build

In game: /biomehud (settings menu), /biomehud toggle
