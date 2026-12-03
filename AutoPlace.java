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

@Mod(modid = AutoPlace.MODID, name = "AutoPlace", version = "5.1", clientSideOnly = true)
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
     * Главный фикс:
     * Ставим блок, когда игрок ещё на последних пикселях текущего блока,
     * чтобы после постановки он оказывался именно на краю нового блока.
     */
    private void landingPlace(Minecraft mc, EntityPlayerSP player, ItemStack stack, double dx, double dz) {
        if (player.motionY >= 0) return; // только падаем

        AxisAlignedBB aabb = player.getEntityBoundingBox();
        double minY = aabb.minY;
        double predictedMinY = minY + player.motionY;
        int floorY = MathHelper.floor_double(minY);

        // === КЛЮЧЕВОЙ ФИКС ===
        double frac = minY - floorY;                 // 0.0 ... 1.0
        boolean lastPixels = frac < 0.12;            // последние \~2 пикселя
        boolean aboutToCross = predictedMinY <= floorY;

        if (!lastPixels && !aboutToCross) {
            return;
        }

        // Лучшее предсказание позиции
        double predX = player.posX + dx * 0.55 + player.motionX * 0.45;
        double predZ = player.posZ + dz * 0.55 + player.motionZ * 0.45;

        int minBX = MathHelper.floor_double(aabb.minX + dx) - 1;
        int maxBX = MathHelper.floor_double(aabb.maxX + dx) + 1;
        int minBZ = MathHelper.floor_double(aabb.minZ + dz) - 1;
        int maxBZ = MathHelper.floor_double(aabb.maxZ + dz) + 1;

        for (int depth = 0; depth < CLUTCH_DEPTH; depth++) {
            int targetY = floorY - 1 - depth;

            List<BlockPos> candidates = new ArrayList<>();
            for (int x = minBX; x <= maxBX; x++) {
                for (int z = minBZ; z <= maxBZ; z++) {
                    BlockPos pos = new BlockPos(x, targetY, z);
                    if (mc.theWorld.isAirBlock(pos)) {
                        candidates.add(pos);
                    }
                }
            }

            if (candidates.isEmpty()) continue;

            // Сортируем по близости к предсказанной позиции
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

            // Сначала пробуем поставить прямо в воздух
            for (BlockPos target : candidates) {
                if (placeAt(mc, player, stack, target)) {
                    return;
                }
            }

            // Fallback — кликаем по соседнему твёрдому блоку
            for (BlockPos target : candidates) {
                for (EnumFacing side : SIDES) {
                    BlockPos neighbor = target.offset(side);
                    if (!mc.theWorld.isAirBlock(neighbor) && isSolid(mc, neighbor)) {
                        if (placeAt(mc, player, stack, neighbor)) {
                            placeAt(mc, player, stack, target);
                            return;
                        }
                    }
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

    private boolean placeAt(Minecraft mc, EntityPlayerSP player, ItemStack stack, BlockPos pos) {
        for (EnumFacing face : EnumFacing.values()) {
            if (face == EnumFacing.UP) continue;

            BlockPos neighbor = pos.offset(face);
            if (mc.theWorld.isAirBlock(neighbor)) continue;
            if (!isSolid(mc, neighbor)) continue;

            EnumFacing clickFace = face.getOpposite();
            if (clickFace(mc, player, stack, neighbor, clickFace)) {
                return true;
            }
        }
        return false;
    }

    private boolean clickFace(Minecraft mc, EntityPlayerSP player, ItemStack stack, BlockPos pos, EnumFacing face) {
        double hx = pos.getX() + 0.5 + face.getFrontOffsetX() * 0.5;
        double hy = pos.getY() + 0.5 + face.getFrontOffsetY() * 0.5;
        double hz = pos.getZ() + 0.5 + face.getFrontOffsetZ() * 0.5;

        if (face == EnumFacing.UP) {
            hy = pos.getY() + 0.99;
        } else if (face == EnumFacing.DOWN) {
            hy = pos.getY() + 0.01;
        }

        Vec3 hitVec = new Vec3(hx, hy, hz);

        boolean result = mc.playerController.onPlayerRightClick(
                player,
                mc.theWorld,
                stack,
                pos,
                face,
                hitVec
        );

        if (result) {
            player.swingItem();
            return true;
        }
        return false;
    }
}
