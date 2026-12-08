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
import net.minecraft.util.MovingObjectPosition;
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

import java.util.Random;

@Mod(modid = AutoPlace.MODID, name = "AutoPlace", version = "5.3", clientSideOnly = true)
public class AutoPlace {

    public static final String MODID = "autoplace";

    private static final int RMB_GRACE_TICKS = 3;
    private static final int CLUTCH_DEPTH = 2;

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
        // END, а не START: к этому моменту клиент уже отправил серверу позицию и поворот
        // этого тика, поэтому то, что видим мы, совпадает с тем, что знает сервер.
        if (event.phase != TickEvent.Phase.END) return;

        Minecraft mc = Minecraft.func_71410_x();
        if (mc.field_71439_g == null || mc.field_71441_e == null) {
            havePos = false;
            return;
        }

        EntityPlayerSP player = mc.field_71439_g;

        double dx = 0;
        double dz = 0;
        if (havePos) {
            dx = player.field_70165_t - lastX;
            dz = player.field_70161_v - lastZ;
            if (Math.abs(dx) > 1.5 || Math.abs(dz) > 1.5) {
                dx = 0;
                dz = 0;
            }
        }
        lastX = player.field_70165_t;
        lastZ = player.field_70161_v;
        havePos = true;

        tickCounter++;

        // Также обновляем, если ПКМ зажата
        if (Mouse.isButtonDown(1)) {
            lastRmbTick = tickCounter;
        }

        if (TOGGLE.func_151468_f()) {
            enabled = !enabled;
            player.func_145747_a(new ChatComponentText("AutoPlace: " + (enabled ? "ON" : "OFF")));
        }

        if (!enabled) return;
        if (mc.field_71462_r != null) return;

        // Только если недавно нажимали ПКМ
        if (tickCounter - lastRmbTick > RMB_GRACE_TICKS) return;

        // Только в воздухе
        if (player.field_70122_E) return;

        ItemStack stack = player.func_70694_bm();
        if (stack == null || !(stack.func_77973_b() instanceof ItemBlock)) return;

        landingPlace(mc, player, stack, dx, dz);
    }

    /**
     * Ставим блок, когда игрок на последних пикселях текущего блока.
     * Один блок за раз, с небольшой паузой.
     * Блок ставится ТОЛЬКО туда, куда реально смотрит прицел: грань и точка клика берутся
     * из луча взгляда, поэтому сервер видит то же самое и не отменяет установку (меньше призрачных блоков).
     */
    private void landingPlace(Minecraft mc, EntityPlayerSP player, ItemStack stack, double dx, double dz) {
        if (player.field_70181_x >= 0) return; // только падаем

        long now = System.nanoTime();
        if (now < nextPlaceAt) return;          // пауза между постановками

        AxisAlignedBB aabb = player.func_174813_aQ();
        double minY = aabb.field_72338_b;
        double predictedMinY = minY + player.field_70181_x;
        int floorY = MathHelper.func_76128_c(minY);

        double frac = minY - floorY;                 // 0.0 ... 1.0
        boolean lastPixels = frac < edgeThreshold;   // последние ~1-2 пикселя
        boolean aboutToCross = predictedMinY <= floorY;

        if (!lastPixels && !aboutToCross) {
            return;
        }

        // Луч взгляда ровно так, как его посчитает сервер (поворот этого тика)
        MovingObjectPosition mop = player.func_174822_a(MAX_REACH, 1.0F);
        if (mop == null || mop.field_72313_a != MovingObjectPosition.MovingObjectType.BLOCK) {
            return; // прицел не на блоке - ничего не ставим
        }

        EnumFacing face = mop.field_178784_b;
        if (face == EnumFacing.DOWN) return; // по нижней грани не кликаем (как и раньше)

        BlockPos clicked = mop.func_178782_a();
        BlockPos target = clicked.func_177972_a(face);

        // Кликаем по твёрдому блоку, ставим в пустое место
        if (!isSolid(mc, clicked)) return;
        if (!mc.field_71441_e.func_175623_d(target)) return;

        // Место установки - под ногами, не глубже CLUTCH_DEPTH
        int ty = target.func_177956_o();
        if (ty > floorY - 1 || ty < floorY - CLUTCH_DEPTH) return;

        // ... и в пределах хитбокса игрока по X/Z (как и раньше)
        int minBX = MathHelper.func_76128_c(aabb.field_72340_a + dx) - 1;
        int maxBX = MathHelper.func_76128_c(aabb.field_72336_d + dx) + 1;
        int minBZ = MathHelper.func_76128_c(aabb.field_72339_c + dz) - 1;
        int maxBZ = MathHelper.func_76128_c(aabb.field_72334_f + dz) + 1;
        int tx = target.func_177958_n();
        int tz = target.func_177952_p();
        if (tx < minBX || tx > maxBX || tz < minBZ || tz > maxBZ) return;

        if (click(mc, player, stack, clicked, face, mop.field_72307_f)) {
            // Один блок за раз + случайная пауза и новый порог для следующего раза
            nextPlaceAt = now + (90L + rnd.nextInt(80)) * 1000000L;
            edgeThreshold = 0.07 + rnd.nextDouble() * 0.05;
        }
    }

    private boolean isSolid(Minecraft mc, BlockPos pos) {
        IBlockState state = mc.field_71441_e.func_180495_p(pos);
        return state.func_177230_c().func_149688_o().func_76220_a();
    }

    private boolean click(Minecraft mc, EntityPlayerSP player, ItemStack stack, BlockPos pos, EnumFacing face, Vec3 hitVec) {
        boolean result = mc.field_71442_b.func_178890_a(
                player,
                mc.field_71441_e,
                stack,
                pos,
                face,
                hitVec
        );

        if (result) {
            player.func_71038_i(); // взмах руки, как при обычной постановке
            return true;
        }
        return false;
    }
}
