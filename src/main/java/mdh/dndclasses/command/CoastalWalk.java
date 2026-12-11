package mdh.dndclasses.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import mdh.dndclasses.Dndclasses;
import mdh.dndclasses.worldgen.mc.TerrainChunkGenerator;
import mdh.dndclasses.worldgen.terrain.CoastalLandscape;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;

import java.util.ArrayDeque;
import java.util.Deque;

/** An opt-in, fixed-seed Dev scene. The regular generator never places this route. */
@Mod.EventBusSubscriber(modid = Dndclasses.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class CoastalWalk {
    private static final long SEED = CoastalLandscape.SEED;
    private static final int X = 14320;
    private static final Site[] SITES = {
            new Site(X, 27764, 0, -13, "林谷入口"),
            new Site(X, 27124, 180, 0, "雪林信标"),
            new Site(X, 27028, 0, 10, "回望山口"),
            new Site(X, 26996, 180, 12, "望海山肩"),
            new Site(X, 26484, 180, 4, "松雪港")
    };
    private static final Site[] RESHAPED = {
            facing(CoastalLandscape.START_Z, 14343, 27517, -17, "林谷入口"),
            facing(CoastalLandscape.SIGNAL_Z, 14297, 27106, -9, "雪林信标"),
            facing(CoastalLandscape.PASS_Z, 14336, 27212, 12, "回望山口"),
            facing(CoastalLandscape.LOOKOUT_Z, 14318, 26434, 12, "望海山肩"),
            facing(CoastalLandscape.PORT_Z, 14313, 26454, 3, "松雪港")
    };
    private static final String JOURNAL = "dndclasses_coastal_signal_log";
    private static final String DELIVERED = "dndclasses_coastal_signal_delivered";
    private static final Deque<Runnable> pending = new ArrayDeque<>();

    private CoastalWalk() {}

    private static Site facing(int z, int targetX, int targetZ, float pitch, String name) {
        int x = CoastalLandscape.trailX(z);
        return new Site(x, z, (float) Math.toDegrees(Math.atan2(x - targetX, targetZ - z)), pitch, name);
    }

    private static Site[] sites(ServerLevel level) {
        return level.getChunkSource().getGenerator() instanceof TerrainChunkGenerator generator
                && generator.usesCoastalWalk() ? RESHAPED : SITES;
    }

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        if (FMLEnvironment.production) return;
        event.getDispatcher().register(Commands.literal("coastalwalk").requires(s -> s.hasPermission(2))
                .then(Commands.literal("install").executes(ctx -> install(ctx.getSource())))
                .then(Commands.literal("view").then(Commands.argument("stop", IntegerArgumentType.integer(1, SITES.length))
                        .executes(ctx -> view(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "stop") - 1))))
                .then(Commands.literal("inspect").executes(ctx -> inspect(ctx.getSource()))));
    }

    private static boolean valid(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        if (level.dimension().equals(Level.OVERWORLD) && level.getSeed() == SEED
                && level.getChunkSource().getGenerator() instanceof TerrainChunkGenerator generator
                && generator.usesSnapshot() && !generator.usesDragonTerrain()) return true;
        source.sendFailure(Component.literal("请使用种子 " + SEED + " 的「初版地形」或「松雪港样板」主世界。"));
        return false;
    }

    private static int install(CommandSourceStack source) {
        if (!valid(source)) return 0;
        ServerLevel level = source.getLevel();
        Site[] route = sites(level);
        boolean reshaped = route == RESHAPED;
        BlockPos start = route[0].ground(level);
        // The marker also prevents a second installation from applying changes to the scene again.
        BlockPos marker = start.below(2);
        if (!pending.isEmpty() || level.getBlockState(marker).is(Blocks.LODESTONE)) {
            source.sendFailure(Component.literal("样板已安装。用 /coastalwalk view 1 从林谷入口开始。"));
            return 0;
        }
        for (Site site : route) pending.add(() -> post(level, ground(level, site.x() + 3, site.z())));
        if (!reshaped) pending.add(() -> snowGrove(level));
        pending.add(() -> cabin(level, SITES[4].ground(level).west(7)));
        pending.add(() -> dock(level));
        pending.add(() -> {
            BlockPos a = ground(level, X, 26512);
            BlockPos b = ground(level, X, 26511);
            if (Math.abs(a.getY() - b.getY()) == 2) {
                set(level, a.getY() < b.getY() ? a : b, Blocks.COBBLESTONE.defaultBlockState());
            }
        });
        for (int z = route[4].z(); z <= route[0].z(); z += 12) {
            // Cairns are deliberately sparse: they guide the player through the saddle without
            // replacing the hillside with a road cut. The centers alternate in a shallow curve.
            int bend = Math.floorMod(z, 96);
            int x = reshaped ? CoastalLandscape.trailX(z) + 2 : X + (48 - Math.abs(48 - bend)) / 8 - 3;
            int trailZ = z;
            pending.add(() -> {
                BlockPos base = ground(level, x, trailZ);
                if (level.getBlockState(base.below()).getFluidState().isEmpty()
                        && (level.isEmptyBlock(base) || level.getBlockState(base).canBeReplaced())) {
                    set(level, base, Blocks.COBBLESTONE_WALL.defaultBlockState());
                }
            });
        }
        pending.add(() -> {
            set(level, marker, Blocks.LODESTONE.defaultBlockState());
            source.sendSuccess(() -> Component.literal("松雪港样板已安装。/coastalwalk view 1 开始；信标和港边值守屋使用 /coastalwalk inspect。"), false);
        });
        source.sendSuccess(() -> Component.literal("正在布置松雪港样板，请等安装完成提示。"), false);
        return 1;
    }

    @SubscribeEvent
    public static void tick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            var next = pending.poll();
            if (next != null) next.run();
        }
    }

    @SubscribeEvent
    public static void stopped(ServerStoppedEvent event) { pending.clear(); }

    private static int view(CommandSourceStack source, int stop) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        if (!valid(source)) return 0;
        Site site = sites(source.getLevel())[stop];
        var player = source.getPlayerOrException();
        var level = source.getLevel();
        BlockPos p = site.ground(level);
        while ((!level.getBlockState(p).getCollisionShape(level, p).isEmpty()
                || !level.getBlockState(p.above()).getCollisionShape(level, p.above()).isEmpty())
                && p.getY() < level.getMaxBuildHeight() - 2) p = p.above();
        player.teleportTo(level, p.getX() + 0.5, p.getY(), p.getZ() + 0.5, site.yaw(), site.pitch());
        player.sendSystemMessage(Component.literal(site.name() + (stop == 0 ? "：山上的信标好几夜没亮了。" : "")));
        return 1;
    }

    private static int inspect(CommandSourceStack source) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        if (!valid(source)) return 0;
        var player = source.getPlayerOrException();
        var level = source.getLevel();
        var route = sites(level);
        if (!level.getBlockState(route[0].ground(level).below(2)).is(Blocks.LODESTONE)) {
            source.sendFailure(Component.literal("请先用 /coastalwalk install 安装样板，并等待完成提示。"));
            return 0;
        }
        if (near(player, route[1])) {
            if (player.getTags().contains(DELIVERED)) {
                player.sendSystemMessage(Component.literal("出海钟敲响了。信标从今夜开始改用矮灯罩。"));
            } else {
                player.addTag(JOURNAL);
                player.sendSystemMessage(Component.literal("信标的蓄油壶还满着，罩里却结了厚霜。记下情况，翻过山口，送到港边值守屋。"));
            }
            return 1;
        }
        if (near(player, route[4])) {
            if (player.removeTag(JOURNAL)) {
                player.addTag(DELIVERED);
                var reward = new ItemStack(Items.LANTERN);
                if (!player.addItem(reward)) player.drop(reward, false);
                level.playSound(null, player.blockPosition(), net.minecraft.sounds.SoundEvents.BELL_BLOCK,
                        net.minecraft.sounds.SoundSource.BLOCKS, 1f, 1f);
                player.sendSystemMessage(Component.literal("值守人敲了一声钟：‘怪不得船看不见山口。灯给你，回山时照着脚下。’"));
            } else if (player.getTags().contains(DELIVERED)) {
                player.sendSystemMessage(Component.literal("码头已收到巡检记录。船夫在等今晚的第一盏山灯。"));
            } else {
                player.sendSystemMessage(Component.literal("值守人正在记录船期。山上的信标还需要巡查。"));
            }
            return 1;
        }
        source.sendFailure(Component.literal("在雪林信标或港边值守屋附近才能巡检。"));
        return 0;
    }

    private static boolean near(ServerPlayer player, Site site) {
        return site.ground(player.serverLevel()).distSqr(player.blockPosition()) < 19 * 19;
    }

    private static void snowGrove(ServerLevel level) {
        // Break the stand into two groups, with a clearing around the signal light.
        int[][] trunks = {{-16,-20,10},{-24,-8,8},{-14,5,11},{-22,16,9},{-11,26,8},
                {14,-20,9},{23,-12,11},{15,12,8},{25,17,10},{11,29,9},{30,30,8}};
        for (int[] t : trunks) {
            BlockPos p = ground(level, X + t[0], SITES[1].z() + t[1]);
            if (!level.getBlockState(p.below()).getFluidState().isEmpty()) continue;
            for (int y = 0; y < t[2]; y++) set(level, p.above(y), Blocks.SPRUCE_LOG.defaultBlockState());
            for (int y = t[2] - 5; y <= t[2]; y++) {
                int radius = y == t[2] ? 0 : Math.min(3, 1 + (t[2] - y) / 2);
                for (int dz = -radius; dz <= radius; dz++) for (int dx = -radius; dx <= radius; dx++) {
                    if (Math.abs(dx) + Math.abs(dz) > radius + 1 || dx == 0 && dz == 0 && y < t[2]) continue;
                    BlockPos leaf = p.offset(dx, y, dz);
                    if (level.isEmptyBlock(leaf)) set(level, leaf, Blocks.SPRUCE_LEAVES.defaultBlockState()
                            .setValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT, true));
                }
            }
        }
    }

    private static void cabin(ServerLevel level, BlockPos anchor) {
        for (int dz = -3; dz <= 3; dz++) for (int dx = -4; dx <= 4; dx++) {
            var p = anchor.offset(dx, 0, dz);
            for (int y = -1; y >= -10 && level.getBlockState(p.above(y)).getCollisionShape(level, p.above(y)).isEmpty(); y--)
                set(level, p.above(y), Blocks.COBBLESTONE.defaultBlockState());
            set(level, p, Blocks.SPRUCE_PLANKS.defaultBlockState());
            for (int y = 1; y <= 3; y++) {
                boolean wall = Math.abs(dx) == 4 || Math.abs(dz) == 3;
                boolean door = dx == 4 && dz == 0 && y < 3;
                boolean window = wall && y == 2 && Math.abs(dx) == 2;
                set(level, p.above(y), window ? Blocks.GLASS.defaultBlockState() : wall && !door
                        ? Blocks.STRIPPED_SPRUCE_LOG.defaultBlockState() : Blocks.AIR.defaultBlockState());
            }
            if (Math.abs(dx) == 4) {
                for (int y = 4; y < 8 - Math.abs(dz); y++) {
                    set(level, p.above(y), Blocks.STRIPPED_SPRUCE_LOG.defaultBlockState());
                }
            }
        }
        for (int dx = -5; dx <= 5; dx++) for (int dz = -4; dz <= 4; dz++) {
            BlockState roof = dz == 0 ? Blocks.DARK_OAK_PLANKS.defaultBlockState()
                    : Blocks.DARK_OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING,
                            dz < 0 ? Direction.SOUTH : Direction.NORTH);
            set(level, anchor.offset(dx, 8 - Math.abs(dz), dz), roof);
        }
        set(level, anchor.above(), Blocks.BELL.defaultBlockState());
        post(level, anchor.east(6));
    }

    private static void post(ServerLevel level, BlockPos p) {
        set(level, p, Blocks.COBBLESTONE.defaultBlockState());
        set(level, p.above(), Blocks.SPRUCE_FENCE.defaultBlockState());
        set(level, p.above(2), Blocks.LANTERN.defaultBlockState());
    }

    private static void dock(ServerLevel level) {
        var shore = SITES[4].ground(level);
        for (int d = 1; d <= 35; d++) {
            var p = shore.north(d);
            int surface = ground(level, p.getX(), p.getZ()).getY();
            if (surface > shore.getY() + 1) continue;
            for (int dx = -1; dx <= 1; dx++) {
                set(level, p.east(dx), Blocks.SPRUCE_PLANKS.defaultBlockState());
                if (d % 7 == 0 && dx != 0) {
                    for (int y = 1; y <= 7; y++) {
                        var pier = p.east(dx).below(y);
                        if (level.getBlockState(pier).isSolidRender(level, pier)) break;
                        set(level, pier, Blocks.SPRUCE_LOG.defaultBlockState());
                    }
                }
            }
        }
        for (int offset = -9; offset <= 4; offset++) for (int z = -36; z <= -33; z++) {
            set(level, shore.offset(offset, 0, z), Blocks.SPRUCE_PLANKS.defaultBlockState());
        }
    }

    private static BlockPos ground(ServerLevel level, int x, int z) {
        var chunks = level.getChunkSource();
        int y = chunks.getGenerator().getBaseHeight(x, z, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                level, chunks.randomState());
        return new BlockPos(x, y, z);
    }

    private static void set(ServerLevel level, BlockPos pos, BlockState state) {
        level.setBlock(pos, state, 3);
    }

    private record Site(int x, int z, float yaw, float pitch, String name) {
        BlockPos ground(ServerLevel level) { return CoastalWalk.ground(level, x, z); }
    }
}
