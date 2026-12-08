package com.example.autoplace;

import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.BlockPos;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.MathHelper;
import net.minecraft.util.Vec3;
import net.minecraftforge.client.event.MouseEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.client.registry.ClientRegistry;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

@Mod(modid = AutoPlace.MODID, name = "AutoPlace", version = "5.2", clientSideOnly = true)
public class AutoPlace {

    public static final String MODID = "autoplace";

    private static final int RMB_GRACE_TICKS = 3;
    private static final int CLUTCH_DEPTH = 2;

    private static final EnumFacing[] SIDES = {
            EnumFacing.NORTH, EnumFacing.SOUTH, EnumFacing.EAST, EnumFacing.WEST
    };

    private static final KeyBinding TOGGLE = new KeyBinding("Toggle AutoPlace", Keyboard.KEY_R, "AutoPlace");

    private boolean enabled = false;
    private int tickCounter = 0;
    private int lastRmbTick = -1000;
    private boolean havePos = false;
    private double lastX = 0;
    private double lastZ = 0;

    // --- "как человек" ---
    private final Random rnd = new Random();
    private long nextPlaceAt = 0L;          // не чаще, чем раз в 90-170 мс
    private double edgeThreshold = 0.09;    // порог "последних пикселей", слегка плавает
    private static final double MAX_REACH = 4.5;

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        ClientRegistry.registerKeyBinding(TOGGLE);
        MinecraftForge.EVENT_BUS.register(this);
    }

    @SubscribeEvent
    public void onMouse(MouseEvent event) {
        if (event.button == 1 && event.buttonstate) {
            lastRmbTick = tickCounter;
        }
    }

    @SubscribeEvent
    public void onTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.START) return;

        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null || mc.theWorld == null) {
            havePos = false;
            return;
        }

        EntityPlayerSP player = mc.thePlayer;

        double dx = 0;
        double dz = 0;
        if (havePos) {
            dx = player.posX - lastX;
            dz = player.posZ - lastZ;
            if (Math.abs(dx) > 1.5 || Math.abs(dz) > 1.5) {
                dx = 0;
                dz = 0;
            }
        }
        lastX = player.posX;
        lastZ = player.posZ;
        havePos = true;

        tickCounter++;

        // Также обновляем, если ПКМ зажата
        if (Mouse.isButtonDown(1)) {
            lastRmbTick = tickCounter;
        }

        if (TOGGLE.isPressed()) {
            enabled = !enabled;
            player.addChatMessage(new ChatComponentText("AutoPlace: " + (enabled ? "ON" : "OFF")));
        }

        if (!enabled) return;
        if (mc.currentScreen != null) return;

        // Только если недавно нажимали ПКМ
        if (tickCounter - lastRmbTick > RMB_GRACE_TICKS) return;

        // Только в воздухе
        if (player.onGround) return;

        ItemStack stack = player.getHeldItem();
        if (stack == null || !(stack.getItem() instanceof ItemBlock)) return;

        landingPlace(mc, player, stack, dx, dz);
    }

    /**
     * Ставим блок, когда игрок на последних пикселях текущего блока.
     * Один блок за раз, с небольшой паузой, с лёгким разбросом точки клика.
     */
    private void landingPlace(Minecraft mc, EntityPlayerSP player, ItemStack stack, double dx, double dz) {
        if (player.motionY >= 0) return; // только падаем

        long now = System.nanoTime();
        if (now < nextPlaceAt) return;          // пауза между постановками

        AxisAlignedBB aabb = player.getEntityBoundingBox();
        double minY = aabb.minY;
        double predictedMinY = minY + player.motionY;
        int floorY = MathHelper.floor_double(minY);

        double frac = minY - floorY;                 // 0.0 ... 1.0
        boolean lastPixels = frac < edgeThreshold;   // последние ~1-2 пикселя
        boolean aboutToCross = predictedMinY <= floorY;

        if (!lastPixels && !aboutToCross) {
            return;
        }

        double predX = player.posX + dx * 0.55 + player.motionX * 0.45;
        double predZ = player.posZ + dz * 0.55 + player.motionZ * 0.45;

        int minBX = MathHelper.floor_double(aabb.minX + dx) - 1;
        int maxBX = MathHelper.floor_double(aabb.maxX + dx) + 1;
        int minBZ = MathHelper.floor_double(aabb.minZ + dz) - 1;
        int maxBZ = MathHelper.floor_double(aabb.maxZ + dz) + 1;

        for (int depth = 0; depth < CLUTCH_DEPTH; depth++) {
            int targetY = floorY - 1 - depth;

            List<BlockPos> candidates = new ArrayList<BlockPos>();
            for (int x = minBX; x <= maxBX; x++) {
                for (int z = minBZ; z <= maxBZ; z++) {
                    BlockPos pos = new BlockPos(x, targetY, z);
                    if (mc.theWorld.isAirBlock(pos)) {
                        candidates.add(pos);
                    }
                }
            }

            if (candidates.isEmpty()) continue;

            // Ближайший к предсказанной позиции — первым
            final double px = predX;
            final double pz = predZ;
            Collections.sort(candidates, new Comparator<BlockPos>() {
                @Override
                public int compare(BlockPos a, BlockPos b) {
                    double da = sq(a.getX() + 0.5 - px) + sq(a.getZ() + 0.5 - pz);
                    double db = sq(b.getX() + 0.5 - px) + sq(b.getZ() + 0.5 - pz);
                    return Double.compare(da, db);
                }
            });

            for (BlockPos target : candidates) {
                if (placeAt(mc, player, stack, target)) {
                    // Один блок за раз + случайная пауза и новый порог для следующего раза
                    nextPlaceAt = now + (90L + rnd.nextInt(80)) * 1000000L;
                    edgeThreshold = 0.07 + rnd.nextDouble() * 0.05;
                    return;
                }
            }
        }
    }

    private static double sq(double v) {
        return v * v;
    }

    private boolean isSolid(Minecraft mc, BlockPos pos) {
        IBlockState state = mc.theWorld.getBlockState(pos);
        return state.getBlock().getMaterial().isSolid();
    }

    /** Точка клика на грани: у самого края по нормали, по остальным осям — с разбросом. */
    private Vec3 humanHit(BlockPos pos, EnumFacing face) {
        double hx = pos.getX() + 0.5;
        double hy = pos.getY() + 0.5;
        double hz = pos.getZ() + 0.5;

        if (face == EnumFacing.UP) {
            hx = pos.getX() + 0.2 + rnd.nextDouble() * 0.6;
            hz = pos.getZ() + 0.2 + rnd.nextDouble() * 0.6;
            hy = pos.getY() + 0.99;
        } else if (face == EnumFacing.DOWN) {
            hx = pos.getX() + 0.2 + rnd.nextDouble() * 0.6;
            hz = pos.getZ() + 0.2 + rnd.nextDouble() * 0.6;
            hy = pos.getY() + 0.01;
        } else {
            // боковая грань: по высоте — нижняя половина (чтобы плиты/ступени не переворачивались)
            hy = pos.getY() + 0.1 + rnd.nextDouble() * 0.35;
            if (face.getFrontOffsetX() != 0) {
                hx = pos.getX() + 0.5 + face.getFrontOffsetX() * 0.5;
                hz = pos.getZ() + 0.15 + rnd.nextDouble() * 0.7;
            } else {
                hz = pos.getZ() + 0.5 + face.getFrontOffsetZ() * 0.5;
                hx = pos.getX() + 0.15 + rnd.nextDouble() * 0.7;
            }
        }
        return new Vec3(hx, hy, hz);
    }

    /** Ставит блок в pos, кликая по ближайшей к игроку грани соседнего твёрдого блока. */
    private boolean placeAt(Minecraft mc, EntityPlayerSP player, ItemStack stack, BlockPos pos) {
        double ex = player.posX;
        double ey = player.posY + player.getEyeHeight();
        double ez = player.posZ;

        final List<Object[]> options = new ArrayList<Object[]>(); // {neighbor, clickFace, hitVec, dist}
        for (EnumFacing face : EnumFacing.values()) {
            if (face == EnumFacing.UP) continue;

            BlockPos neighbor = pos.offset(face);
            if (mc.theWorld.isAirBlock(neighbor)) continue;
            if (!isSolid(mc, neighbor)) continue;

            EnumFacing clickFace = face.getOpposite();
            Vec3 hit = humanHit(neighbor, clickFace);
            double dist = Math.sqrt(sq(hit.xCoord - ex) + sq(hit.yCoord - ey) + sq(hit.zCoord - ez));
            if (dist > MAX_REACH) continue; // не дальше, чем достаёт рука
            options.add(new Object[]{neighbor, clickFace, hit, Double.valueOf(dist)});
        }

        // Сначала грань, которая ближе всего к игроку
        Collections.sort(options, new Comparator<Object[]>() {
            @Override
            public int compare(Object[] a, Object[] b) {
                return Double.compare(((Double) a[3]).doubleValue(), ((Double) b[3]).doubleValue());
            }
        });

        for (Object[] o : options) {
            if (click(mc, player, stack, (BlockPos) o[0], (EnumFacing) o[1], (Vec3) o[2])) {
                return true;
            }
        }
        return false;
    }

    private boolean click(Minecraft mc, EntityPlayerSP player, ItemStack stack, BlockPos pos, EnumFacing face, Vec3 hitVec) {
        boolean result = mc.playerController.onPlayerRightClick(
                player,
                mc.theWorld,
                stack,
                pos,
                face,
                hitVec
        );

        if (result) {
            player.swingItem(); // взмах руки, как при обычной постановке
            return true;
        }
        return false;
    }
}
