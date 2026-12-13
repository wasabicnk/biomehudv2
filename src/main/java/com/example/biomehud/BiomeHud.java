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
        boolean idle = true;        // breathing / blinking
        boolean react = true;       // animations that follow player movement
        boolean rest = true;        // random rest animations after 10 s standing still
        boolean armsSync = true;    // both arms always move together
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

    enum Anim {
        IDLE(false, false), WALK(false, true), SPRINT(false, true), JUMP(false, false), FALL(false, false),
        CROUCH(false, true), SWIM(false, true), BOAT(false, true), CART(false, true), MOUNT(false, true),
        ELYTRA(false, true), CLIMB(false, true), SLEEP(false, false),
        SIT(true, false), READ(true, false), PACE(true, false), HUM(true, false), STRETCH(true, false), LOOK(true, false);
        final boolean rest, moves;
        Anim(boolean r, boolean m) { rest = r; moves = m; }
    }

    static class State {
        // ---- player activity tracking (drives the character animation)
        static Anim anim = Anim.IDLE, restAnim = null, lastRest = null;
        static long animStart, idleSince = System.currentTimeMillis(), restEnd, nextRestAt;
        static boolean hasLast, moving;
        static double lastX, lastY, lastZ, speed, vy;
        static final java.util.Random RNG = new java.util.Random();

        static boolean ready;
        static String curKey, pendKey;
        static int pendTicks;
        static String curBg = "plains", prevBg = "plains", curName = "", prevName = "";
        static String line2 = "";
        static Weather weather = Weather.CLEAR;
        static long transStart = -1;
        static final long TRANS_MS = 1500;

        static void trackActivity(net.minecraft.client.player.LocalPlayer player) {
            double px = player.getX(), py = player.getY(), pz = player.getZ();
            if (hasLast) {
                double dx = px - lastX, dz = pz - lastZ;
                speed = Math.sqrt(dx * dx + dz * dz);
                vy = py - lastY;
            } else { speed = 0; vy = 0; hasLast = true; }
            lastX = px; lastY = py; lastZ = pz;
            moving = speed > 0.02;

            Anim a;
            if (player.isSleeping()) a = Anim.SLEEP;
            else if (player.isFallFlying()) a = Anim.ELYTRA;
            else if (player.getVehicle() != null) {
                String vn = player.getVehicle().getClass().getSimpleName().toLowerCase();
                a = (vn.contains("boat") || vn.contains("raft")) ? Anim.BOAT : vn.contains("minecart") ? Anim.CART : Anim.MOUNT;
            }
            else if (player.isSwimming() || (player.isInWater() && !player.onGround())) a = Anim.SWIM;
            else if (player.onClimbable() && !player.onGround()) a = Anim.CLIMB;
            else if (!player.onGround()) a = vy > 0.01 ? Anim.JUMP : Anim.FALL;
            else if (player.isCrouching()) a = Anim.CROUCH;
            else if (moving) a = player.isSprinting() ? Anim.SPRINT : Anim.WALK;
            else a = Anim.IDLE;

            long now = System.currentTimeMillis();
            if (a != Anim.IDLE) { idleSince = now; restAnim = null; }
            else if (restAnim == null) {
                if (now - idleSince >= 10_000 && now >= nextRestAt) {
                    Anim[] opts = {Anim.SIT, Anim.READ, Anim.PACE, Anim.HUM, Anim.STRETCH, Anim.LOOK};
                    Anim pick;
                    do { pick = opts[RNG.nextInt(opts.length)]; } while (pick == lastRest);
                    restAnim = pick;
                    long dur = switch (pick) {
                        case SIT -> 12000 + RNG.nextInt(6000);
                        case READ -> 14000 + RNG.nextInt(6000);
                        case PACE -> 7600 + 7600 * RNG.nextInt(2);
                        case HUM -> 8000 + RNG.nextInt(4000);
                        case STRETCH -> 4000;
                        default -> 6400;
                    };
                    restEnd = now + dur;
                }
            } else if (now >= restEnd) {
                lastRest = restAnim; restAnim = null; nextRestAt = now + 2000 + RNG.nextInt(3000);
            }
            Anim shown = a != Anim.IDLE ? a : (restAnim != null ? restAnim : Anim.IDLE);
            if (shown != anim) { anim = shown; animStart = now; }
        }

        static void tick(Minecraft mc) {
            var level = mc.level;
            var player = mc.player;
            if (level == null || player == null) { ready = false; curKey = null; pendKey = null; hasLast = false; return; }
            var pos = player.blockPosition();
            trackActivity(player);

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
        if (p.contains("void")) return "void";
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
        static final Identifier SKIN_F = Identifier.fromNamespaceAndPath(ID, "textures/gui/skin_flip.png");
        static final Identifier SKIN_BLINK_F = Identifier.fromNamespaceAndPath(ID, "textures/gui/skin_blink_flip.png");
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

            // 2) chibi character: movement / rest animation, or hop + cheer while the biome changes
            boolean forced = ConfigScreen.forced >= 0;
            Anim an = animation(c);
            long now = System.currentTimeMillis();
            double at = (now - (forced ? ConfigScreen.forcedStart : State.animStart)) / 1000.0;
            boolean mv = forced ? an.moves : (State.moving || Math.abs(State.vy) > 0.01);
            Pose po;
            if (trans) {
                an = Anim.IDLE;
                po = pose(an, t, at, c.armsSync, false);
                po.bodyDy = -(int) (Math.abs(Math.sin(p * Math.PI * 2)) * 4);
                if (p > 0.1f && p < 0.9f) { po.armL = po.armR = -3 + ((now / 140) % 2 == 0 ? 0 : 1); po.armSpread = 1; }
            } else {
                po = pose(an, t, at, c.armsSync, mv);
            }
            if (!c.idle && an == Anim.IDLE) { po.headDy = 0; po.armL = po.armR = 0; po.blink = false; }
            drawChar(g, an, po, t, at);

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

        // ================================================================ animation rig
        static class Pose {
            int x, bodyDy, legRows = 5, legL, legR, spread, armL, armR, armSpread, headDx, headDy;
            boolean flip, headFlip, blink;
        }

        static Anim animation(Cfg c) {
            if (ConfigScreen.forced >= 0) return Anim.values()[ConfigScreen.forced];
            Anim a = State.anim;
            if (a.rest ? !c.rest : (a != Anim.IDLE && !c.react)) return Anim.IDLE;
            return a;
        }

        static void stride(Pose p, int f, boolean sync, int lift) {
            p.legL = f == 0 ? lift : 0;
            p.legR = f == 2 ? lift : 0;
            p.bodyDy = f % 2 == 1 ? -1 : 0;
            if (sync) { p.armL = p.armR = f % 2 == 0 ? 1 : 0; }
            else { p.armL = f == 0 ? -1 : f == 2 ? 1 : 0; p.armR = -p.armL; }
        }

        static Pose pose(Anim a, double t, double at, boolean sync, boolean moving) {
            Pose p = new Pose();
            int f = (int) (t / 0.2) % 4;
            int breathe = Math.sin(t * 2.4) > 0 ? 0 : 1;
            p.blink = (System.currentTimeMillis() % 3600) < 140;
            switch (a) {
                case IDLE -> { p.headDy = breathe; p.armL = p.armR = breathe; }
                case WALK -> stride(p, f, sync, 2);
                case SPRINT -> {
                    int g = (int) (t / 0.12) % 4;
                    p.legL = g == 0 ? 3 : 0; p.legR = g == 2 ? 3 : 0; p.bodyDy = g % 2 == 1 ? -2 : 0; p.headDx = 1;
                    if (sync) p.armL = p.armR = -2; else { p.armL = g < 2 ? -3 : -1; p.armR = g < 2 ? -1 : -3; }
                }
                case JUMP -> { p.bodyDy = -3; p.legL = p.legR = 2; p.armL = p.armR = -3; p.armSpread = 1; }
                case FALL -> { p.bodyDy = -2; p.legL = p.legR = 1; p.armL = p.armR = -2 + (int) (t / 0.12) % 2; p.armSpread = 1; }
                case CROUCH -> {
                    p.legRows = 3; p.headDx = 1; p.headDy = 1; p.armL = p.armR = 1;
                    if (moving) { int g = (int) (t / 0.25) % 4; p.legL = g == 0 ? 1 : 0; p.legR = g == 2 ? 1 : 0; }
                }
                case SWIM -> {
                    int k = (int) (Math.sin(t * 4) * 1.5 + 1.5);
                    p.bodyDy = 2; p.armSpread = 1;
                    p.armL = p.armR = -3 + k;
                    if (!sync) p.armR = -3 + (2 - Math.min(2, k));
                }
                case BOAT -> {
                    p.bodyDy = -1 + (Math.sin(t * 1.6) > 0 ? 0 : 1); p.legRows = 3;
                    p.armL = p.armR = moving ? ((int) (t / 0.45) % 2 == 0 ? 0 : 2) : 1;
                }
                case CART, MOUNT -> {
                    p.bodyDy = -2 + (moving && (int) (t / 0.1) % 2 == 0 ? 1 : 0); p.legRows = 3; p.armL = p.armR = -1;
                }
                case ELYTRA -> { p.bodyDy = -5; p.spread = -1; }
                case CLIMB -> {
                    int g = moving ? (int) (t / 0.25) % 4 : 0;
                    p.legL = g < 2 ? 2 : 0; p.legR = g < 2 ? 0 : 2;
                    if (sync) p.armL = p.armR = -3; else { p.armL = g < 2 ? -4 : -2; p.armR = g < 2 ? -2 : -4; }
                }
                case SLEEP -> { p.bodyDy = -3; p.legRows = 3; p.blink = true; p.headDy = 1; }
                case SIT -> { p.legRows = 3; p.spread = 1; p.armL = p.armR = 2; p.headDy = (at % 3.5) < 0.35 ? 1 : 0; }
                case READ -> { p.legRows = 3; p.spread = 1; p.armL = p.armR = -2; p.armSpread = -1; p.headDy = 1; }
                case PACE -> {
                    double u = at % 7.6;
                    boolean walking = true;
                    if (u < 3.0) p.x = (int) (u / 3.0 * 24);
                    else if (u < 3.8) { p.x = 24; p.flip = u > 3.4; walking = false; }
                    else if (u < 6.8) { p.x = 24 - (int) ((u - 3.8) / 3.0 * 24); p.flip = true; }
                    else { p.x = 0; p.flip = u < 7.2; walking = false; }
                    if (walking) stride(p, f, sync, 2); else { p.headDy = breathe; p.armL = p.armR = breathe; }
                }
                case HUM -> {
                    p.headDx = (int) Math.round(Math.sin(t * 2.2));
                    p.armL = p.armR = Math.sin(t * 4.4) > 0 ? 0 : 1;
                }
                case STRETCH -> {
                    double u = at % 4.0;
                    if (u < 2.6) { p.armL = p.armR = u < 0.3 ? -4 : -7; p.armSpread = 1; p.bodyDy = u < 0.3 ? 0 : -1; }
                    else { p.headDy = breathe; p.armL = p.armR = breathe; }
                }
                case LOOK -> { p.headFlip = ((int) (at / 1.6)) % 2 == 1; p.headDy = breathe; p.armL = p.armR = breathe; }
            }
            return p;
        }

        static int AX2;   // mirror axis * 2 (the character mirrors around its torso centre)

        static int mxl(int x, int w, boolean f) { return f ? AX2 - x - w : x; }

        static void part(GuiGraphicsExtractor g, int u, int v, int w, int h, int x, int y, int dw, int dh,
                         boolean f, Identifier tex) {
            Identifier t = tex != null ? tex : (f ? SKIN_F : SKIN);
            blit(g, t, mxl(x, dw, f), y, dw, dh, f ? 64 - u - w : u, v, w, h, 64, 64);
        }

        static void obox(GuiGraphicsExtractor g, int x, int y, int w, int h, boolean f) {
            rect(g, mxl(x, w, f) - 1, y - 1, w + 2, h + 2, OUTLINE);
        }

        static void shade(GuiGraphicsExtractor g, int x, int y, int w, int h, int color, boolean f) {
            rect(g, mxl(x, w, f), y, w, h, color);
        }

        /** Outlined props: all outlines first, then all fills, so adjacent rects share one outline. */
        static void prop(GuiGraphicsExtractor g, int[]... r) {
            for (int[] q : r) rect(g, q[0] - 1, q[1] - 1, q[2] + 2, q[3] + 2, OUTLINE);
            for (int[] q : r) rect(g, q[0], q[1], q[2], q[3], q[4]);
        }

        static void water(GuiGraphicsExtractor g, int top, int alpha, double t) {
            rect(g, 0, top, PW, PH - top, (alpha << 24) | 0x3A9AE0);
            rect(g, 0, top, PW, 1, 0xE6BFE4FF);
            for (int i = 0; i < 6; i++) rect(g, (int) ((i * 17 + t * 8) % PW), top + 2 + (i % 3) * 3, 5, 1, 0x96C8E6FF);
        }

        static void drawChar(GuiGraphicsExtractor g, Anim a, Pose p, double t, double at) {
            int tx = 20 + p.x, gy = GROUND + p.bodyDy;
            AX2 = 2 * tx + 11;
            boolean f = p.flip;
            int ly = gy - p.legRows, ty = ly - 9;
            rect(g, tx - 6, GROUND, 22, 1, 0x55000000);              // ground shadow (stays on the floor)

            // ---- props behind the character
            switch (a) {
                case CLIMB -> {
                    int off = (int) (t * 6) % 4;
                    rect(g, tx + 1, 0, 1, PH, 0xFF704C26); rect(g, tx + 10, 0, 1, PH, 0xFF704C26);
                    for (int y = -4 + off; y < PH; y += 4) rect(g, tx + 1, y, 10, 1, 0xFF966A34);
                }
                case BOAT -> {
                    water(g, GROUND, 0x96, t);
                    prop(g, new int[]{tx - 8, gy, 27, 2, 0xFFB07C3E}, new int[]{tx - 7, gy + 2, 25, 2, 0xFF8A5A2A},
                            new int[]{tx - 5, gy + 4, 21, 1, 0xFF5A3818}, new int[]{tx - 9, gy - 3, 3, 4, 0xFF8A5A2A},
                            new int[]{tx + 18, gy - 3, 3, 4, 0xFF8A5A2A});
                }
                case CART -> prop(g, new int[]{tx - 7, gy - 1, 26, 5, 0xFF9696A0}, new int[]{tx - 7, gy - 3, 26, 2, 0xFF6E6E78},
                        new int[]{tx - 4, gy + 4, 3, 3, 0xFF2A2A30}, new int[]{tx + 11, gy + 4, 3, 3, 0xFF2A2A30});
                case MOUNT -> prop(g, new int[]{tx - 7, gy - 1, 26, 5, 0xFF8A5A3A}, new int[]{tx - 7, gy - 3, 26, 2, 0xFFB07848},
                        new int[]{tx - 5, gy + 4, 3, 5, 0xFF6A4228}, new int[]{tx + 14, gy + 4, 3, 5, 0xFF6A4228});
                case SLEEP -> {
                    prop(g, new int[]{tx - 8, GROUND - 2, 38, 3, 0xFF784C28}, new int[]{tx - 8, GROUND - 12, 3, 12, 0xFF784C28},
                            new int[]{tx + 25, GROUND - 8, 3, 8, 0xFF784C28});
                    prop(g, new int[]{tx - 6, GROUND - 14, 12, 4, 0xFFF6F6F6});
                }
                case ELYTRA -> {
                    int flap = (int) (t * 5) % 3;
                    int n = 13;
                    int[][] wl = new int[n * 2][];
                    for (int dx = 0; dx < n; dx++) {
                        int top = ty + 6 - (int) (dx * 0.75) - flap, h = 7 - dx / 3;
                        int col = dx % 4 != 0 ? 0xFF8E84A6 : 0xFF6A6084;
                        wl[dx] = new int[]{tx - 2 - dx, top, 1, h, col};
                        wl[n + dx] = new int[]{tx + 12 + dx, top, 1, h, col};
                    }
                    prop(g, wl);
                }
                default -> { }
            }

            // ---- legs (bottom rows of leg + pants), symmetric around the torso
            int[][] legs = {{tx + 1 - p.spread, 4, 20, 4, 36, p.legR}, {tx + 6 + p.spread, 20, 52, 4, 52, p.legL}};
            for (int[] l : legs) {
                int rows = Math.max(1, p.legRows - l[5]), v0 = 12 - rows;
                obox(g, l[0], ly, 4, rows, f);
                part(g, l[1], l[2] + v0, 4, rows, l[0], ly, 4, rows, f, null);
                part(g, l[3], l[4] + v0, 4, rows, l[0], ly, 4, rows, f, null);
            }
            // ---- torso: side strip (3) + front (8), top 9 rows
            obox(g, tx, ty, 11, 9, f);
            part(g, 16, 20, 3, 9, tx, ty, 3, 9, f, null); part(g, 20, 20, 8, 9, tx + 3, ty, 8, 9, f, null);
            part(g, 16, 36, 3, 9, tx, ty, 3, 9, f, null); part(g, 20, 36, 8, 9, tx + 3, ty, 8, 9, f, null);
            shade(g, tx, ty, 3, 9, 0x46000000, f);
            shade(g, tx + 3, ty, 8, 2, 0x3C000000, f);
            // ---- arms: identical size, mirrored outside the torso
            int[][] arms = {{tx - 3 - p.armSpread, 44, 23, 44, 39, p.armR}, {tx + 11 + p.armSpread, 36, 55, 52, 55, p.armL}};
            for (int[] r : arms) {
                obox(g, r[0], ty + r[5], 3, 9, f);
                part(g, r[1], r[2], 3, 9, r[0], ty + r[5], 3, 9, f, null);
                part(g, r[3], r[4], 3, 9, r[0], ty + r[5], 3, 9, f, null);
            }
            // ---- head: side strip (hair side, 4) + front (16) + hat layer
            boolean hf = f ^ p.headFlip;
            int hy = ty - 16 + p.headDy, hx = tx - 1 + p.headDx, sx = hx - 4;
            obox(g, sx, hy, 20, 16, hf);
            part(g, 0, 8, 8, 8, sx, hy, 4, 16, hf, null);
            part(g, 8, 8, 8, 8, hx, hy, 16, 16, hf, p.blink ? (hf ? SKIN_BLINK_F : SKIN_BLINK) : null);
            part(g, 32, 8, 8, 8, sx, hy, 4, 16, hf, null);
            part(g, 40, 8, 8, 8, hx, hy, 16, 16, hf, null);
            shade(g, sx, hy, 4, 16, 0x46000000, hf);

            // ---- props in front of the character
            switch (a) {
                case BOAT -> {
                    int k = (int) (t * 3);
                    for (int sgn = -1; sgn <= 1; sgn += 2) {
                        int x0 = sgn < 0 ? tx - 3 : tx + 14;
                        for (int i = 0; i < 7; i++) rect(g, x0 + sgn * (i + k % 2), ty + 5 + i, 2, 1, 0xFF785028);
                    }
                    rect(g, tx - 8, gy + 1, 27, 1, 0x32FFFFFF);
                }
                case SWIM -> water(g, GROUND - 8, 0x96, t);
                case READ -> {
                    prop(g, new int[]{tx + 1, ty + 3, 11, 7, 0xFF603C22});
                    rect(g, tx + 2, ty + 4, 4, 5, 0xFFF6ECCE); rect(g, tx + 7, ty + 4, 4, 5, 0xFFF6ECCE);
                    rect(g, tx + 6, ty + 4, 1, 5, 0xFF967850);
                    for (int yy = 5; yy <= 7; yy += 2) { rect(g, tx + 3, ty + yy, 2, 1, 0xFFAAA082); rect(g, tx + 8, ty + yy, 2, 1, 0xFFAAA082); }
                    if ((int) (at / 2.6) % 2 == 1 && at % 2.6 < 0.4) rect(g, tx + 8, ty + 4, 2, 5, 0xFFFFFAE6);
                }
                case HUM -> {
                    int[] cols = {0xFFFFD65A, 0xFFFF96C8, 0xFF8CDCFF};
                    for (int i = 0; i < 3; i++) {
                        int nx = (int) (tx + 17 + i * 4 + Math.sin(t * 2 + i) * 1.5);
                        int ny = (int) (gy - 24 - ((t * 7 + i * 5) % 16));
                        rect(g, nx, ny + 4, 2, 2, OUTLINE); rect(g, nx + 1, ny, 1, 5, OUTLINE); rect(g, nx + 2, ny, 2, 1, OUTLINE);
                        rect(g, nx, ny + 4, 2, 2, cols[i]); rect(g, nx + 1, ny, 1, 5, cols[i]); rect(g, nx + 2, ny, 2, 1, cols[i]);
                    }
                }
                case SLEEP -> {
                    prop(g, new int[]{tx - 5, ty + 7, 32, GROUND - ty - 8, 0xFFC83C3C});
                    rect(g, tx - 5, ty + 7, 32, 1, 0xFFE86E6E);
                    rect(g, tx + 6, ty + 8, 1, GROUND - ty - 9, 0xFFA02830); rect(g, tx + 16, ty + 8, 1, GROUND - ty - 9, 0xFFA02830);
                    int zy = ty - 2 - (int) (t * 3) % 4;
                    for (int i = 0; i < 3; i++) {
                        int sz = 1 + i, xx = tx + 17 + i * 4, yy = zy - i * 5;
                        rect(g, xx, yy, sz + 2, 1, 0xFFFFFFFF); rect(g, xx, yy + sz + 1, sz + 2, 1, 0xFFFFFFFF);
                        for (int j = 0; j < sz; j++) rect(g, xx + sz + 1 - j, yy + 1 + j, 1, 1, 0xFFFFFFFF);
                    }
                }
                case SPRINT -> {
                    int sh = (int) (t * 20) % 2;
                    for (int i = 0; i < 3; i++) rect(g, tx - 14 - i * 3 - sh, GROUND - 8 - i * 6, 9 - i, 1, 0xA0FFFFFF);
                }
                case ELYTRA -> {
                    for (int i = 0; i < 4; i++) rect(g, ((4 + i * 5 - (int) (t * 50)) % PW + PW) % PW, 6 + i * 7, 10, 1, 0x8CFFFFFF);
                }
                default -> { }
            }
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
                case "void" -> twinkle(g, ms, 18, 0xFF9A8AD8);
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
        /** Index into Anim.values() of the animation being previewed, or -1 for the real one. */
        static int forced = -1;
        static long forcedStart;

        ConfigScreen() { super(Component.literal("Biome HUD")); }

        private void btn(int x, int y, int w, String label, Runnable action) {
            addRenderableWidget(Button.builder(Component.literal(label), b -> {
                action.run();
                Cfg.save();
                rebuildWidgets();
            }).bounds(x, y, w, 20).build());
        }

        /** [-big][-small] label [+small][+big] */
        private void stepper(int x, int y, int w, String label, int small, int big, java.util.function.IntConsumer apply) {
            btn(x, y, 24, "-" + big, () -> apply.accept(-big));
            btn(x + 24, y, 24, "-" + small, () -> apply.accept(-small));
            Button l = Button.builder(Component.literal(label), b -> { }).bounds(x + 48, y, w - 96, 20).build();
            l.active = false;
            addRenderableWidget(l);
            btn(x + w - 48, y, 24, "+" + small, () -> apply.accept(small));
            btn(x + w - 24, y, 24, "+" + big, () -> apply.accept(big));
        }

        private static String onOff(boolean b) { return b ? "ON" : "OFF"; }

        @Override
        protected void init() {
            Cfg c = Cfg.I;
            int cw = 150, gap = 6, row = 22;
            int lx = this.width / 2 - cw - gap / 2, rx = this.width / 2 + gap / 2;
            int y = Math.max(24, this.height / 2 - 80);

            // left column: layout
            btn(lx, y, cw, "HUD: " + onOff(c.enabled), () -> c.enabled = !c.enabled);
            btn(lx, y + row, cw, "Position: " + ANCHORS[c.anchor], () -> c.anchor = (c.anchor + 1) % 9);
            stepper(lx, y + row * 2, cw, "X: " + c.offsetX, 1, 10, d -> c.offsetX += d);
            stepper(lx, y + row * 3, cw, "Y: " + c.offsetY, 1, 10, d -> c.offsetY += d);
            stepper(lx, y + row * 4, cw, "Size: " + c.size + "%", 5, 25, d -> c.size = Math.max(50, Math.min(400, c.size + d)));
            btn(lx, y + row * 5, cw, "Text: " + onOff(c.showText), () -> c.showText = !c.showText);

            // right column: effects + animation
            btn(rx, y, cw, "Weather fx: " + onOff(c.effects), () -> c.effects = !c.effects);
            btn(rx, y + row, cw, "Biome transition: " + onOff(c.transitions), () -> c.transitions = !c.transitions);
            btn(rx, y + row * 2, cw, "Idle breathing: " + onOff(c.idle), () -> c.idle = !c.idle);
            btn(rx, y + row * 3, cw, "Move animations: " + onOff(c.react), () -> c.react = !c.react);
            btn(rx, y + row * 4, cw, "Rest animations: " + onOff(c.rest), () -> c.rest = !c.rest);
            btn(rx, y + row * 5, cw, "Arms: " + (c.armsSync ? "In sync" : "Alternate"), () -> c.armsSync = !c.armsSync);

            // bottom row
            String pv = forced < 0 ? "Auto" : Anim.values()[forced].name().toLowerCase();
            btn(lx, y + row * 6 + 4, cw, "Preview: " + pv, () -> {
                forced = forced + 1 >= Anim.values().length ? -1 : forced + 1;
                forcedStart = System.currentTimeMillis();
            });
            btn(rx, y + row * 6 + 4, 72, "Reset", () -> Cfg.I = new Cfg());
            addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose())
                    .bounds(rx + 78, y + row * 6 + 4, 72, 20).build());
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
            forced = -1;
            Cfg.save();
            Minecraft.getInstance().gui.setScreen(null);
        }
    }
}
