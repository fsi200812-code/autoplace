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

@Mod(modid = AutoPlace.MODID, name = "AutoPlace", version = "5.2-Telly", clientSideOnly = true)
public class AutoPlace {

    public static final String MODID = "autoplace";

    private static final int RMB_GRACE_TICKS = 4;
    private static final int CLUTCH_DEPTH = 2;

    // Насколько рано ставить (под Speed Telly лучше чуть раньше)
    // 0.18–0.22 обычно хорошо заходит
    private static final double EARLY_THRESHOLD = 0.19;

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

        if (Mouse.isButtonDown(1)) {
            lastRmbTick = tickCounter;
        }

        if (TOGGLE.isPressed()) {
            enabled = !enabled;
            player.addChatMessage(new ChatComponentText("§bAutoPlace Telly: " + (enabled ? "§aON" : "§cOFF")));
        }

        if (!enabled) return;
        if (mc.currentScreen != null) return;
        if (tickCounter - lastRmbTick > RMB_GRACE_TICKS) return;
        if (player.onGround) return;

        ItemStack stack = player.getHeldItem();
        if (stack == null || !(stack.getItem() instanceof ItemBlock)) return;

        landingPlace(mc, player, stack, dx, dz);
    }

    private void landingPlace(Minecraft mc, EntityPlayerSP player, ItemStack stack, double dx, double dz) {
        if (player.motionY >= 0.05) return; // почти не падаем — не трогаем

        AxisAlignedBB aabb = player.getEntityBoundingBox();
        double minY = aabb.minY;
        double predictedMinY = minY + player.motionY;
        int floorY = MathHelper.floor_double(minY);

        double frac = minY - floorY;

        // Для Speed Telly ставим раньше, чем на самом последнем пикселе
        boolean shouldPlace = frac < EARLY_THRESHOLD || predictedMinY <= floorY;

        if (!shouldPlace) return;

        // Улучшенное предсказание под диагональ (телли)
        double predX = player.posX + dx * 0.45 + player.motionX * 0.7;
        double predZ = player.posZ + dz * 0.45 + player.motionZ * 0.7;

        // Чуть расширяем зону поиска в сторону движения
        double moveLen = Math.sqrt(dx * dx + dz * dz);
        if (moveLen > 0.01) {
            predX += (dx / moveLen) * 0.15;
            predZ += (dz / moveLen) * 0.15;
        }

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

            // Сначала самые близкие к предсказанной точке
            for (BlockPos target : candidates) {
                if (placeAt(mc, player, stack, target)) {
                    return;
                }
            }

            // Fallback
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

            if (clickFace(mc, player, stack, neighbor, face.getOpposite())) {
                return true;
            }
        }
        return false;
    }

    private boolean clickFace(Minecraft mc, EntityPlayerSP player, ItemStack stack, BlockPos pos, EnumFacing face) {
        double hx = pos.getX() + 0.5 + face.getFrontOffsetX() * 0.5;
        double hy = pos.getY() + 0.5 + face.getFrontOffsetY() * 0.5;
        double hz = pos.getZ() + 0.5 + face.getFrontOffsetZ() * 0.5;

        // Для телли чуть смещаем точку клика вниз — стабильнее
        if (face.getAxis().isHorizontal()) {
            hy = pos.getY() + 0.15;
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
