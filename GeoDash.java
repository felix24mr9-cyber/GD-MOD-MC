package com.example.geodash;

import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * GeoDash: /gd start  -> te lleva a un nivel en el cielo, auto-corres hacia delante,
 * saltas con ESPACIO, mueres al chocar con un muro, pincho o caer a un hueco.
 * Musica (disco Pigstep) y efectos de sonido vanilla. /gd stop para salir.
 */
public class GeoDash implements ModInitializer {
    static final int LEN = 220;          // longitud del nivel
    static final double SPEED = 0.28;    // bloques por tick
    static final String MUSIC = "minecraft:music_disc.pigstep";

    static class Run {
        int sx, sz, floorY, attempt = 1, grace = 15;
        boolean wasGround = true;
        double lastX;
        double ox, oy, oz; // posicion original
    }

    static final Map<UUID, Run> RUNS = new HashMap<>();

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
            dispatcher.register(Commands.literal("gd")
                .then(Commands.literal("start").executes(ctx -> start(ctx)))
                .then(Commands.literal("stop").executes(ctx -> stop(ctx)))));
        ServerTickEvents.END_SERVER_TICK.register(GeoDash::tick);
    }

    // ---------- comandos ----------
    static int start(CommandContext<CommandSourceStack> ctx) {
        try {
            ServerPlayer p = ctx.getSource().getPlayerOrException();
            MinecraftServer server = ctx.getSource().getServer();
            if (RUNS.containsKey(p.getUUID())) return 0;
            ServerLevel level = (ServerLevel) p.level();
            Run r = new Run();
            r.sx = p.getBlockX();
            r.sz = p.getBlockZ();
            r.floorY = p.getBlockY() + 30;
            r.ox = p.getX(); r.oy = p.getY(); r.oz = p.getZ();
            buildLevel(level, r);
            RUNS.put(p.getUUID(), r);
            respawn(server, p, r);
            cmd(server, p, "playsound " + MUSIC + " master @s ~ ~ ~ 2 1");
            p.displayClientMessage(Component.literal("GeoDash! Salta con ESPACIO. /gd stop para salir."), false);
        } catch (Exception e) { e.printStackTrace(); }
        return 1;
    }

    static int stop(CommandContext<CommandSourceStack> ctx) {
        try {
            ServerPlayer p = ctx.getSource().getPlayerOrException();
            finish(ctx.getSource().getServer(), p, false);
        } catch (Exception e) { e.printStackTrace(); }
        return 1;
    }

    static void finish(MinecraftServer server, ServerPlayer p, boolean won) {
        Run r = RUNS.remove(p.getUUID());
        if (r == null) return;
        cmd(server, p, "stopsound @s * " + MUSIC);
        cmd(server, p, String.format(java.util.Locale.ROOT, "tp @s %.2f %.2f %.2f", r.ox, r.oy, r.oz));
        clearLevel((ServerLevel) p.level(), r);
        if (won) {
            cmd(server, p, "playsound minecraft:ui.toast.challenge_complete master @s ~ ~ ~ 1 1");
            p.displayClientMessage(Component.literal("NIVEL COMPLETADO en " + r.attempt + " intento(s)!"), false);
        }
    }

    // ---------- bucle del juego ----------
    static void tick(MinecraftServer server) {
        Iterator<Map.Entry<UUID, Run>> it = RUNS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Run> e = it.next();
            ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
            if (p == null) { it.remove(); continue; }
            Run r = e.getValue();

            // avance automatico
            var dm = p.getDeltaMovement();
            p.setDeltaMovement(SPEED, dm.y, 0);
            p.hurtMarked = true;

            // sonido de salto
            boolean ground = p.onGround();
            if (r.wasGround && !ground && p.getDeltaMovement().y > 0.1) {
                cmd(server, p, "playsound minecraft:block.note_block.bit master @s ~ ~ ~ 0.6 1.6");
            }
            r.wasGround = ground;

            if (r.grace > 0) { r.grace--; r.lastX = p.getX(); continue; }

            ServerLevel level = (ServerLevel) p.level();
            boolean blocked = p.getX() - r.lastX < 0.08;
            boolean spike = level.getBlockState(p.blockPosition()).is(Blocks.POINTED_DRIPSTONE);
            boolean fell = p.getY() < r.floorY - 2;
            r.lastX = p.getX();

            int pct = (int) Math.max(0, Math.min(100, (p.getX() - r.sx) * 100 / LEN));
            p.displayClientMessage(Component.literal("Intento " + r.attempt + "  |  " + pct + "%"), true);

            if (p.getX() >= r.sx + LEN) { finish(server, p, true); it.remove(); continue; }

            if (blocked || spike || fell) {
                r.attempt++;
                cmd(server, p, "playsound minecraft:entity.generic.explode master @s ~ ~ ~ 1 1.3");
                cmd(server, p, "particle minecraft:explosion ~ ~1 ~");
                respawn(server, p, r);
                cmd(server, p, "stopsound @s * " + MUSIC);
                cmd(server, p, "playsound " + MUSIC + " master @s ~ ~ ~ 2 1");
            }
        }
    }

    static void respawn(MinecraftServer server, ServerPlayer p, Run r) {
        cmd(server, p, String.format(java.util.Locale.ROOT, "tp @s %.2f %d %.2f -90 0",
                r.sx + 1.5, r.floorY + 1, r.sz + 0.5));
        p.setDeltaMovement(0, 0, 0);
        r.grace = 15;
        r.lastX = r.sx + 1.5;
        r.wasGround = true;
    }

    // ---------- generacion del nivel ----------
    static void buildLevel(ServerLevel level, Run r) {
        clearLevel(level, r);
        for (int x = 0; x <= LEN + 2; x++) {
            for (int y = 0; y <= 6; y++) {
                set(level, r.sx + x, r.floorY + y, r.sz - 1, Blocks.GLASS);
                set(level, r.sx + x, r.floorY + y, r.sz + 1, Blocks.GLASS);
            }
            set(level, r.sx + x, r.floorY, r.sz, Blocks.SMOOTH_STONE);
        }
        Random rnd = new Random(1337);
        int x = 14;
        while (x < LEN - 12) {
            int type = rnd.nextInt(5);
            int fy = r.floorY + 1;
            switch (type) {
                case 0 -> set(level, r.sx + x, fy, r.sz, Blocks.POINTED_DRIPSTONE);
                case 1 -> { set(level, r.sx + x, fy, r.sz, Blocks.POINTED_DRIPSTONE);
                            set(level, r.sx + x + 1, fy, r.sz, Blocks.POINTED_DRIPSTONE); }
                case 2 -> { int w = 2 + rnd.nextInt(2);
                            for (int i = 0; i < w; i++) set(level, r.sx + x + i, r.floorY, r.sz, Blocks.AIR); }
                case 3 -> set(level, r.sx + x, fy, r.sz, Blocks.SEA_LANTERN);
                default -> { set(level, r.sx + x, fy, r.sz, Blocks.SEA_LANTERN);
                             set(level, r.sx + x + 3, fy, r.sz, Blocks.POINTED_DRIPSTONE); }
            }
            x += 8 + rnd.nextInt(4);
        }
        for (int y = 0; y <= 3; y++) {
            set(level, r.sx + LEN, r.floorY + y, r.sz, Blocks.GOLD_BLOCK);
        }
        set(level, r.sx + LEN, r.floorY + 1, r.sz, Blocks.AIR); // meta: pasar la linea
    }

    static void clearLevel(ServerLevel level, Run r) {
        for (int x = -1; x <= LEN + 3; x++)
            for (int y = 0; y <= 8; y++)
                for (int z = -1; z <= 1; z++)
                    set(level, r.sx + x, r.floorY + y, r.sz + z, Blocks.AIR);
    }

    static void set(ServerLevel level, int x, int y, int z, net.minecraft.world.level.block.Block b) {
        level.setBlock(new BlockPos(x, y, z), b.defaultBlockState(), 2);
    }

    // ---------- util ----------
    static void cmd(MinecraftServer server, ServerPlayer p, String c) {
        server.getCommands().performPrefixedCommand(
            server.createCommandSourceStack().withSuppressedOutput(),
            "execute as " + p.getScoreboardName() + " at @s run " + c);
    }
}
