package com.example.biomehud;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.LightLayer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Biome HUD: client-side weather + biome indicator with an animated chibi character. */
public class BiomeHud implements ClientModInitializer {
    public static final String ID = "biomehud";
    static final int PW = 96, PH = 48, GROUND = 36, STRIP = 20;
    static boolean openConfig = false;

    @Override
    public void onInitializeClient() {
        Cfg.load();

        HudElementRegistry.attachElementBefore(VanillaHudElements.CHAT,
                Identifier.fromNamespaceAndPath(ID, "biome_hud"),
                (g, dt) -> Renderer.render(g, false));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            State.tick(client);
            if (openConfig) {
                openConfig = false;
                client.gui.setScreen(new ConfigScreen());
            }
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            LiteralArgumentBuilder<FabricClientCommandSource> root = LiteralArgumentBuilder.literal("biomehud");
            root.executes(c -> { openConfig = true; return 1; });
            root.then(LiteralArgumentBuilder.<FabricClientCommandSource>literal("toggle").executes(c -> {
                Cfg.I.enabled = !Cfg.I.enabled;
                Cfg.save();
                c.getSource().sendFeedback(Component.literal("Biome HUD: " + (Cfg.I.enabled ? "ON" : "OFF")));
                return 1;
            }));
            dispatcher.register(root);
        });
    }

    // ------------------------------------------------------------------ config
    static class Cfg {
        static Cfg I = new Cfg();
        private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
        boolean enabled = true;
        int anchor = 0;          // 0..8 = 3x3 grid (row-major from top-left)
        int offsetX = 4, offsetY = 4;
        int size = 100;          // percent, 50..400 (100 = one art pixel per GUI pixel)
        boolean effects = true;  // rain/snow/particles
        boolean transitions = true;
        boolean idle = true;
        boolean showText = true;

        static Path file() { return FabricLoader.getInstance().getConfigDir().resolve("biomehud.json"); }
        static void load() {
            try {
                Path f = file();
                if (Files.exists(f)) {
                    Cfg c = GSON.fromJson(Files.readString(f, StandardCharsets.UTF_8), Cfg.class);
                    if (c != null) I = c;
                }
            } catch (Exception e) { e.printStackTrace(); }
            I.size = Math.max(50, Math.min(400, I.size));
            I.anchor = Math.max(0, Math.min(8, I.anchor));
        }
        static void save() {
            try { Files.writeString(file(), GSON.toJson(I), StandardCharsets.UTF_8); }
            catch (Exception e) { e.printStackTrace(); }
        }
    }

    // ------------------------------------------------------------------ state
    enum Weather {
        CLEAR("Clear"), RAIN("Rain"), STORM("Thunderstorm"), SNOW("Snow"),
        DRY("Dry"), UNDER("Underground"), NONE("No weather");
        final String label;
        Weather(String l) { label = l; }
    }

    static class State {
        static boolean ready;
        static String curKey, pendKey;
        static int pendTicks;
        static String curBg = "plains", prevBg = "plains", curName = "", prevName = "";
        static String line2 = "";
        static Weather weather = Weather.CLEAR;
        static long transStart = -1;
        static final long TRANS_MS = 1500;

        static void tick(Minecraft mc) {
            var level = mc.level;
            var player = mc.player;
            if (level == null || player == null) { ready = false; curKey = null; pendKey = null; return; }
            var pos = player.blockPosition();

            String dim = idPath(lastId(level.dimension().toString()));
            boolean nether = dim.contains("nether"), end = dim.contains("end");
            String biomeId = lastId(level.getBiome(pos).unwrapKey().map(k -> k.toString()).orElse("minecraft:plains"));
            String path = idPath(biomeId), ns = idNs(biomeId);

            boolean under = false, deep = false;
            if (!nether && !end) {
                under = level.getBrightness(LightLayer.SKY, pos) == 0 && pos.getY() < 55;
                deep = pos.getY() < 0;
            }

            // Ask the game what actually falls here (biome + altitude), exactly like vanilla rain rendering.
            String prec = level.getBiome(pos).value().getPrecipitationAt(pos, level.getSeaLevel()).name();
            Weather w;
            if (nether || end) w = Weather.NONE;
            else if (under) w = Weather.UNDER;
            else if (!level.isRaining()) w = Weather.CLEAR;
            else if (prec.equals("NONE")) w = Weather.DRY;
            else if (prec.equals("SNOW")) w = Weather.SNOW;
            else w = level.isThundering() ? Weather.STORM : Weather.RAIN;
            weather = w;
            line2 = w == Weather.UNDER ? "Underground  Y " + pos.getY() : w.label;

            String bg = resolveBg(nether, end, under, deep, path);
            String name = displayName(ns, path);
            String key = dim + "|" + biomeId + "|" + (under ? (deep ? "D" : "U") : "S");

            if (!ready || curKey == null) {
                ready = true; curKey = key; pendKey = null;
                curBg = prevBg = bg; curName = prevName = name; transStart = -1;
                return;
            }
            if (key.equals(curKey)) { pendKey = null; return; }
            if (!key.equals(pendKey)) { pendKey = key; pendTicks = 0; return; }
            if (++pendTicks < 10) return;   // must stay ~0.5s in the new zone

            prevBg = curBg; prevName = curName;
            curBg = bg; curName = name; curKey = key; pendKey = null;
            transStart = Cfg.I.transitions ? System.currentTimeMillis() : -1;
        }

        static float progress() {
            if (transStart < 0) return 1f;
            float p = (System.currentTimeMillis() - transStart) / (float) TRANS_MS;
            if (p >= 1f) { transStart = -1; return 1f; }
            return Math.max(0f, p);
        }
    }

    // ------------------------------------------------------------------ biome helpers
    private static final Pattern ID_PAT = Pattern.compile("[a-z0-9_.\\-]+:[a-z0-9_./\\-]+");

    static String lastId(String s) {
        Matcher m = ID_PAT.matcher(s.toLowerCase());
        String last = null;
        while (m.find()) last = m.group();
        return last != null ? last : "minecraft:" + s.toLowerCase();
    }
    static String idPath(String id) { int i = id.indexOf(':'); return i >= 0 ? id.substring(i + 1) : id; }
    static String idNs(String id) { int i = id.indexOf(':'); return i >= 0 ? id.substring(0, i) : "minecraft"; }

    static String resolveBg(boolean nether, boolean end, boolean under, boolean deep, String p) {
        if (nether) {
            if (p.contains("soul_sand")) return "soul_sand";
            if (p.contains("crimson")) return "crimson";
            if (p.contains("warped")) return "warped";
            if (p.contains("basalt")) return "basalt";
            return "nether_wastes";
        }
        if (end) return "end";
        if (p.contains("lush_caves")) return "lush_caves";
        if (p.contains("dripstone")) return "dripstone";
        if (p.contains("deep_dark")) return "deep_dark";
        if (under) return deep ? "deepslate" : "cave";
        if (p.contains("mushroom")) return "mushroom";
        if (p.contains("pale_garden")) return "pale";
        if (p.contains("cherry")) return "cherry";
        if (p.contains("dappled")) return "dappled_forest";
        if (p.contains("swamp") || p.contains("mangrove")) return "swamp";
        if (p.contains("jungle") || p.contains("bamboo")) return "jungle";
        if (p.contains("desert")) return "desert";
        if (p.contains("badlands")) return "badlands";
        if (p.contains("savanna")) return "savanna";
        if (p.contains("dark_forest")) return "dark_forest";
        if (p.contains("birch")) return "birch";
        if (p.contains("frozen_river") || p.contains("frozen_ocean") || p.contains("snowy_beach")) return "snowy";
        if (p.contains("river")) return "river";
        if (p.contains("beach") || p.contains("stony_shore")) return "beach";
        if (p.contains("ocean")) return "ocean";
        if (p.contains("frozen_peaks") || p.contains("jagged_peaks")) return "peaks";
        if (p.contains("snow") || p.contains("ice_spikes") || p.contains("grove")) return "snowy";
        if (p.contains("taiga")) return "taiga";
        if (p.contains("windswept") || p.contains("stony") || p.contains("peaks")) return "mountain";
        if (p.contains("forest")) return "forest";
        return "plains";
    }

    static String displayName(String ns, String path) {
        String key = "biome." + ns + "." + path.replace('/', '.');
        String s = Component.translatable(key).getString();
        if (!s.equals(key)) return s;
        StringBuilder sb = new StringBuilder();
        for (String w : path.replace('/', ' ').replace('_', ' ').split(" ")) {
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ renderer
    static class Renderer {
        static final Identifier SKIN = Identifier.fromNamespaceAndPath(ID, "textures/gui/skin.png");
        static final Identifier SKIN_BLINK = Identifier.fromNamespaceAndPath(ID, "textures/gui/skin_blink.png");
        static final Map<String, Identifier> TEX = new HashMap<>();
        static final int OUTLINE = 0xFF1A1210;

        static float F = 1f;      // art pixel -> GUI pixel factor
        static int OX, OY;        // panel origin in GUI pixels

        static Identifier bgTex(String name) {
            return TEX.computeIfAbsent(name, n -> Identifier.fromNamespaceAndPath(ID, "textures/gui/bg/" + n + ".png"));
        }

        static int hash(int n) {
            n = (n ^ 61) ^ (n >>> 16); n *= 9; n ^= n >>> 4; n *= 0x27d4eb2d; n ^= n >>> 15;
            return n & 0x7fffffff;
        }

        static int rx(float v) { return Math.round(v * F); }

        /** Fill a rectangle given in art pixels. */
        static void rect(GuiGraphicsExtractor g, float x, float y, float w, float h, int color) {
            g.fill(OX + rx(x), OY + rx(y), OX + rx(x + w), OY + rx(y + h), color);
        }

        /** Blit a texture region to a rectangle given in art pixels. */
        static void blit(GuiGraphicsExtractor g, Identifier tex, int x, int y, int w, int h,
                         int u, int v, int rw, int rh, int tw, int th) {
            int x0 = rx(x), y0 = rx(y);
            g.blit(RenderPipelines.GUI_TEXTURED, tex, OX + x0, OY + y0, u, v,
                    Math.max(1, rx(x + w) - x0), Math.max(1, rx(y + h) - y0), rw, rh, tw, th);
        }

        static int[] position(int bw, int bh) {
            Minecraft mc = Minecraft.getInstance();
            int sw = mc.getWindow().getGuiScaledWidth(), sh = mc.getWindow().getGuiScaledHeight();
            Cfg c = Cfg.I;
            int col = c.anchor % 3, row = c.anchor / 3;
            int x = col == 0 ? c.offsetX : col == 1 ? (sw - bw) / 2 + c.offsetX : sw - bw - c.offsetX;
            int y = row == 0 ? c.offsetY : row == 1 ? (sh - bh) / 2 + c.offsetY : sh - bh - c.offsetY;
            return new int[]{x, y};
        }

        static void render(GuiGraphicsExtractor g, boolean preview) {
            Cfg c = Cfg.I;
            if (!preview && (!c.enabled || !State.ready)) return;
            Minecraft mc = Minecraft.getInstance();
            F = c.size / 100f;
            int pw = rx(PW), ph = rx(PH);
            float p = State.progress();
            boolean trans = p < 1f;

            String name = p < 0.5f ? State.prevName : State.curName;
            if (preview && name.isEmpty()) name = "Preview";
            int strip = c.showText ? STRIP : 0;
            int textW = c.showText ? Math.max(mc.font.width(name) + 8, mc.font.width(State.line2) + 21) : 0;
            int bw = Math.max(pw, textW), bh = ph + strip;
            int[] pos = position(bw, bh);
            OX = pos[0]; OY = pos[1];
            double t = (System.currentTimeMillis() % 100000000L) / 1000.0;

            // 1) background (pixel dissolve during biome transition)
            if (!trans) {
                blit(g, bgTex(State.curBg), 0, 0, PW, PH, 0, 0, PW, PH, PW, PH);
            } else {
                for (int cy = 0; cy < 6; cy++) {
                    for (int cx = 0; cx < 12; cx++) {
                        float thr = (cx / 11f) * 0.55f + ((hash(cx * 31 + cy * 7) % 1000) / 1000f) * 0.35f;
                        String n = p >= thr ? State.curBg : State.prevBg;
                        blit(g, bgTex(n), cx * 8, cy * 8, 8, 8, cx * 8, cy * 8, 8, 8, PW, PH);
                    }
                }
            }

            // 2) chibi character (hops + waves while the biome transition plays)
            int hop = trans ? (int) (Math.abs(Math.sin(p * Math.PI * 2)) * 4) : 0;
            chibi(g, t, hop, trans && p > 0.1f && p < 0.9f, c.idle);

            // 3) weather + ambient effects
            if (c.effects) effects(g, t);

            // 4) frame + text strip
            g.outline(OX, OY, pw, ph, 0xFF111111);
            if (c.showText) {
                int sy = OY + ph;
                g.fill(OX, sy, OX + bw, sy + strip, 0xDD161616);
                g.outline(OX, sy, bw, strip, 0xFF111111);
                g.text(mc.font, trim(mc, name, bw - 8), OX + 4, sy + 2, 0xFFFFFFFF, true);
                icon(g, OX + 4, sy + 11, State.weather);
                g.text(mc.font, trim(mc, State.line2, bw - 20), OX + 15, sy + 11, 0xFFDDDDDD, true);
            }
        }

        static String trim(Minecraft mc, String s, int max) {
            if (mc.font.width(s) <= max) return s;
            while (s.length() > 1 && mc.font.width(s + "...") > max) s = s.substring(0, s.length() - 1);
            return s + "...";
        }

        static void skin(GuiGraphicsExtractor g, Identifier tex, int u, int v, int w, int h, int x, int y, int dw, int dh) {
            blit(g, tex, x, y, dw, dh, u, v, w, h, 64, 64);
        }

        static void box(GuiGraphicsExtractor g, int x, int y, int w, int h) { rect(g, x - 1, y - 1, w + 2, h + 2, OUTLINE); }

        /**
         * Minecraft Live style chibi, 3/4 view facing right, 1px black outline per part.
         * Alex (slim) model. All numbers are in art pixels.
         */
        static void chibi(GuiGraphicsExtractor g, double t, int hop, boolean wave, boolean idle) {
            long ms = System.currentTimeMillis();
            int tx = 20, gy = GROUND - hop;
            int breathe = idle && Math.sin(t * 2.4) > 0 ? 0 : 1;
            int headDy = breathe;
            int armDy = breathe;                                   // both arms always move together
            if (wave) armDy = -3 + ((ms / 140) % 2 == 0 ? 0 : 1);  // cheer: both arms up together
            boolean blink = idle && (ms % 3600) < 140;

            rect(g, tx - 6, GROUND, 22, 1, 0x55000000);            // ground shadow (stays on the floor)

            // legs: bottom 5 rows of leg + pants, symmetric around the torso
            int ly = gy - 5;
            int[][] legs = {{tx + 1, 4, 27, 4, 43}, {tx + 6, 20, 59, 4, 59}};
            for (int[] l : legs) {
                box(g, l[0], ly, 4, 5);
                skin(g, SKIN, l[1], l[2], 4, 5, l[0], ly, 4, 5);
                skin(g, SKIN, l[3], l[4], 4, 5, l[0], ly, 4, 5);
            }
            // torso: right side strip (3) + front (8), top 9 rows
            int ty = ly - 9;
            box(g, tx, ty, 11, 9);
            skin(g, SKIN, 16, 20, 3, 9, tx, ty, 3, 9); skin(g, SKIN, 20, 20, 8, 9, tx + 3, ty, 8, 9);
            skin(g, SKIN, 16, 36, 3, 9, tx, ty, 3, 9); skin(g, SKIN, 20, 36, 8, 9, tx + 3, ty, 8, 9);
            rect(g, tx, ty, 3, 9, 0x46000000);                     // side shading
            rect(g, tx + 3, ty, 8, 2, 0x3C000000);                 // head shadow on chest
            // arms: identical size, mirrored 3 px outside the torso, same animation
            int[][] arms = {{tx - 3, 44, 23, 44, 39}, {tx + 11, 36, 55, 52, 55}};
            for (int[] a : arms) {
                box(g, a[0], ty + armDy, 3, 9);
                skin(g, SKIN, a[1], a[2], 3, 9, a[0], ty + armDy, 3, 9);
                skin(g, SKIN, a[3], a[4], 3, 9, a[0], ty + armDy, 3, 9);
            }
            // head: right side strip (hair side, 4 px) + front (16 px), plus hat layer
            int hy = ty - 16 + headDy, hx = tx - 1, sx = tx - 5;
            box(g, sx, hy, 20, 16);
            skin(g, SKIN, 0, 8, 8, 8, sx, hy, 4, 16);
            skin(g, blink ? SKIN_BLINK : SKIN, 8, 8, 8, 8, hx, hy, 16, 16);
            skin(g, SKIN, 32, 8, 8, 8, sx, hy, 4, 16);
            skin(g, SKIN, 40, 8, 8, 8, hx, hy, 16, 16);
            rect(g, sx, hy, 4, 16, 0x46000000);
        }

        // ---------------------------------------------------------------- effects (art-pixel coordinates)
        static void effects(GuiGraphicsExtractor g, double t) {
            Weather w = State.weather;
            long ms = System.currentTimeMillis();
            if (w == Weather.RAIN || w == Weather.STORM) {
                boolean storm = w == Weather.STORM;
                rect(g, 0, 0, PW, GROUND, storm ? 0x44000000 : 0x28000000);
                rain(g, t, storm ? 64 : 34, storm ? 0xB08FB4FF : 0x909BC4FF);
                if (storm) {
                    long ph = ms % 6500;
                    if (ph < 90) rect(g, 0, 0, PW, PH, 0x77FFFFFF);
                    else if (ph > 190 && ph < 260) rect(g, 0, 0, PW, PH, 0x44FFFFFF);
                }
            } else if (w == Weather.SNOW) {
                rect(g, 0, 0, PW, GROUND, 0x18FFFFFF);
                snow(g, t, 44);
            }
            switch (State.curBg) {
                case "nether_wastes" -> rise(g, t, 16, 0xFFFFA030, 12, 28);
                case "crimson" -> rise(g, t, 16, 0xFFFF7A5A, 10, 24);
                case "soul_sand" -> rise(g, t, 16, 0xFF5FEFFF, 8, 20);
                case "warped" -> rise(g, t, 16, 0xFF7FFFD4, 8, 20);
                case "basalt" -> fall(g, t, 20, 0xAAAAAAAA, 8, 18);
                case "lush_caves" -> rise(g, t, 10, 0xFFD7FF6A, 4, 10);
                case "cherry" -> fall(g, t, 16, 0xFFFFCDE4, 6, 14);
                case "dappled_forest" -> fall(g, t, 14, 0xFFE0802A, 6, 14);
                case "end" -> twinkle(g, ms, 24, 0xFFD8B8FF);
                case "deep_dark" -> twinkle(g, ms, 10, 0xFF38E8F8);
                default -> { }
            }
        }

        static void rain(GuiGraphicsExtractor g, double t, int n, int color) {
            for (int i = 0; i < n; i++) {
                int h = hash(i * 7919 + 13);
                int px = h % PW;
                double sp = 70 + (h >> 8) % 50;
                int py = (int) (((h >> 12) % GROUND + t * sp) % GROUND);
                rect(g, px, py, 1, 3, color);
            }
        }

        static void snow(GuiGraphicsExtractor g, double t, int n) {
            for (int i = 0; i < n; i++) {
                int h = hash(i * 104729 + 7);
                double sp = 10 + (h >> 8) % 14;
                int py = (int) (((h >> 12) % GROUND + t * sp) % GROUND);
                int px = ((h % PW) + (int) Math.round(Math.sin(t * 1.4 + i) * 2) + PW) % PW;
                rect(g, px, py, 1, 1, 0xDDFFFFFF);
            }
        }

        static void rise(GuiGraphicsExtractor g, double t, int n, int color, int spMin, int spMax) {
            for (int i = 0; i < n; i++) {
                int h = hash(i * 15485863 + 3);
                double sp = spMin + (h >> 8) % (spMax - spMin + 1);
                int py = PH - (int) (((h >> 12) % PH + t * sp) % PH);
                int px = ((h % PW) + (int) Math.round(Math.sin(t + i) * 2) + PW) % PW;
                rect(g, px, py, 1, 1, color);
            }
        }

        static void fall(GuiGraphicsExtractor g, double t, int n, int color, int spMin, int spMax) {
            for (int i = 0; i < n; i++) {
                int h = hash(i * 32452843 + 5);
                double sp = spMin + (h >> 8) % (spMax - spMin + 1);
                int py = (int) (((h >> 12) % GROUND + t * sp) % GROUND);
                int px = ((h % PW) + (int) Math.round(Math.sin(t * 0.8 + i) * 3) + PW) % PW;
                rect(g, px, py, 1, 1, color);
            }
        }

        static void twinkle(GuiGraphicsExtractor g, long ms, int n, int color) {
            for (int i = 0; i < n; i++) {
                int h = hash(i * 49979687 + 11);
                if (((ms / 400 + h) % 4) == 0) continue;
                rect(g, h % PW, (h >> 10) % GROUND, 1, 1, color);
            }
        }

        // ---------------------------------------------------------------- 8x8 weather icons
        static void icon(GuiGraphicsExtractor g, int x, int y, Weather w) {
            switch (w) {
                case CLEAR -> {
                    g.fill(x + 2, y + 2, x + 6, y + 6, 0xFFFFD84A);
                    g.fill(x + 3, y, x + 5, y + 1, 0xFFFFD84A); g.fill(x + 3, y + 7, x + 5, y + 8, 0xFFFFD84A);
                    g.fill(x, y + 3, x + 1, y + 5, 0xFFFFD84A); g.fill(x + 7, y + 3, x + 8, y + 5, 0xFFFFD84A);
                }
                case DRY -> {
                    g.fill(x + 2, y + 2, x + 6, y + 6, 0xFFFF9A3A);
                    g.fill(x + 3, y, x + 5, y + 1, 0xFFFF9A3A); g.fill(x + 3, y + 7, x + 5, y + 8, 0xFFFF9A3A);
                    g.fill(x, y + 3, x + 1, y + 5, 0xFFFF9A3A); g.fill(x + 7, y + 3, x + 8, y + 5, 0xFFFF9A3A);
                }
                case RAIN -> {
                    g.fill(x + 1, y + 1, x + 7, y + 4, 0xFFC8D0D8);
                    g.fill(x + 2, y + 5, x + 3, y + 7, 0xFF5AA0FF); g.fill(x + 4, y + 6, x + 5, y + 8, 0xFF5AA0FF);
                    g.fill(x + 6, y + 5, x + 7, y + 7, 0xFF5AA0FF);
                }
                case STORM -> {
                    g.fill(x + 1, y + 1, x + 7, y + 4, 0xFF8A929C);
                    g.fill(x + 4, y + 4, x + 6, y + 5, 0xFFFFE040); g.fill(x + 3, y + 5, x + 5, y + 6, 0xFFFFE040);
                    g.fill(x + 4, y + 6, x + 5, y + 8, 0xFFFFE040);
                }
                case SNOW -> {
                    g.fill(x + 3, y, x + 5, y + 8, 0xFFFFFFFF); g.fill(x, y + 3, x + 8, y + 5, 0xFFFFFFFF);
                    g.fill(x + 1, y + 1, x + 2, y + 2, 0xFFDDEEFF); g.fill(x + 6, y + 1, x + 7, y + 2, 0xFFDDEEFF);
                    g.fill(x + 1, y + 6, x + 2, y + 7, 0xFFDDEEFF); g.fill(x + 6, y + 6, x + 7, y + 7, 0xFFDDEEFF);
                }
                case UNDER -> {
                    g.fill(x + 1, y + 1, x + 7, y + 7, 0xFF7A7A7A);
                    g.fill(x + 2, y + 2, x + 4, y + 4, 0xFF5A5A5A); g.fill(x + 4, y + 4, x + 6, y + 6, 0xFF9A9A9A);
                }
                default -> g.fill(x + 1, y + 3, x + 7, y + 5, 0xFF888888);
            }
        }
    }

    // ------------------------------------------------------------------ config screen
    static class ConfigScreen extends Screen {
        static final String[] ANCHORS = {"Top-left", "Top-center", "Top-right", "Middle-left", "Center",
                "Middle-right", "Bottom-left", "Bottom-center", "Bottom-right"};

        ConfigScreen() { super(Component.literal("Biome HUD")); }

        private void btn(int x, int y, int w, String label, Runnable action) {
            addRenderableWidget(Button.builder(Component.literal(label), b -> {
                action.run();
                Cfg.save();
                rebuildWidgets();
            }).bounds(x, y, w, 20).build());
        }

        private static String onOff(boolean b) { return b ? "ON" : "OFF"; }

        @Override
        protected void init() {
            Cfg c = Cfg.I;
            int left = this.width / 2 - 100;
            int y = Math.max(20, this.height / 2 - 112);
            int row = 21;

            btn(left, y, 200, "HUD: " + onOff(c.enabled), () -> c.enabled = !c.enabled); y += row;
            btn(left, y, 200, "Position: " + ANCHORS[c.anchor], () -> c.anchor = (c.anchor + 1) % 9); y += row;

            btn(left, y, 30, "-10", () -> c.offsetX -= 10);
            btn(left + 30, y, 30, "-1", () -> c.offsetX -= 1);
            Button lx = Button.builder(Component.literal("X offset: " + c.offsetX), b -> { })
                    .bounds(left + 60, y, 80, 20).build();
            lx.active = false;
            addRenderableWidget(lx);
            btn(left + 140, y, 30, "+1", () -> c.offsetX += 1);
            btn(left + 170, y, 30, "+10", () -> c.offsetX += 10);
            y += row;

            btn(left, y, 30, "-10", () -> c.offsetY -= 10);
            btn(left + 30, y, 30, "-1", () -> c.offsetY -= 1);
            Button ly = Button.builder(Component.literal("Y offset: " + c.offsetY), b -> { })
                    .bounds(left + 60, y, 80, 20).build();
            ly.active = false;
            addRenderableWidget(ly);
            btn(left + 140, y, 30, "+1", () -> c.offsetY += 1);
            btn(left + 170, y, 30, "+10", () -> c.offsetY += 10);
            y += row;

            btn(left, y, 30, "-25", () -> c.size = Math.max(50, c.size - 25));
            btn(left + 30, y, 30, "-5", () -> c.size = Math.max(50, c.size - 5));
            Button ls = Button.builder(Component.literal("Size: " + c.size + "%"), b -> { })
                    .bounds(left + 60, y, 80, 20).build();
            ls.active = false;
            addRenderableWidget(ls);
            btn(left + 140, y, 30, "+5", () -> c.size = Math.min(400, c.size + 5));
            btn(left + 170, y, 30, "+25", () -> c.size = Math.min(400, c.size + 25));
            y += row;
            btn(left, y, 200, "Weather / particle effects: " + onOff(c.effects), () -> c.effects = !c.effects); y += row;
            btn(left, y, 200, "Biome transition animation: " + onOff(c.transitions), () -> c.transitions = !c.transitions); y += row;
            btn(left, y, 200, "Idle animation: " + onOff(c.idle), () -> c.idle = !c.idle); y += row;
            btn(left, y, 200, "Text (biome + weather): " + onOff(c.showText), () -> c.showText = !c.showText); y += row;

            btn(left, y, 98, "Reset", () -> Cfg.I = new Cfg());
            addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose())
                    .bounds(left + 102, y, 98, 20).build());
        }

        @Override
        public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
            super.extractRenderState(graphics, mouseX, mouseY, delta);
            Renderer.render(graphics, true);   // live preview at the configured position
            String title = "Biome HUD settings (live preview at its real position)";
            graphics.text(this.font, title, (this.width - this.font.width(title)) / 2, 8, 0xFFFFFFFF, true);
        }

        @Override
        public void onClose() {
            Cfg.save();
            Minecraft.getInstance().gui.setScreen(null);
        }
    }
}
