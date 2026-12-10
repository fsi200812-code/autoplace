package com.example.autoplace;

import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.settings.GameSettings;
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

@Mod(modid = AutoPlace.MODID, name = "AutoPlace", version = "6.0", clientSideOnly = true)
public class AutoPlace {

    public static final String MODID = "autoplace";

    private static final int RMB_GRACE_TICKS = 3;
    private static final int CLUTCH_DEPTH = 2;

    private static final KeyBinding TOGGLE = new KeyBinding("Toggle AutoPlace", Keyboard.KEY_R, "AutoPlace");
    // --- Telly режим ---
    private static final KeyBinding TELLY = new KeyBinding("Toggle Telly mode", Keyboard.KEY_G, "AutoPlace");
    private static final KeyBinding SIDE = new KeyBinding("Telly turn side (left/right)", Keyboard.KEY_V, "AutoPlace");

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

    // --- Telly: скорость кликов (CPS) ---
    private static final double MIN_CPS = 12.0;
    private static final double MAX_CPS = 25.0;
    // Telly включается, когда ты сам кликаешь ПКМ не реже стольки раз в секунду
    private static final int ACTIVATE_CPS = 10;
    private final java.util.ArrayDeque<Long> clickTimes = new java.util.ArrayDeque<Long>();

    // --- Telly: свободная камера ---
    // Камера (твой обзор мышью) не двигается. Мод на время тика подставляет "служебный" поворот,
    // который уходит на сервер и по которому ставятся блоки, а в конце тика возвращает твой обзор.
    private boolean telly = false;
    private int turnSide = 1;               // +1 = поворот вправо (по часовой), -1 = влево
    private boolean spoofing = false;       // подмена поворота активна в этом тике
    private float camYaw, camPitch;         // твой настоящий обзор на момент начала тика
    private float blend = 0f;               // 0 = смотрим как камера, 1 = полный поворот назад
    private int entryTicks = 4;             // за сколько тиков в воздухе делаем разворот (3-5)
    private float dYaw = 180f;              // смещение служебного yaw относительно камеры при blend = 1
    private float dPitch = 0f;              // смещение служебного pitch относительно камеры при blend = 1
    private double jitterU = 0, jitterV = 0; // куда на грани блока "целимся" (меняется каждый прыжок)

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        ClientRegistry.registerKeyBinding(TOGGLE);
        ClientRegistry.registerKeyBinding(TELLY);
        ClientRegistry.registerKeyBinding(SIDE);
        MinecraftForge.EVENT_BUS.register(this);
    }

    @SubscribeEvent
    public void onMouse(MouseEvent event) {
        if (event.button == 1 && event.buttonstate) {
            lastRmbTick = tickCounter;
            clickTimes.addLast(System.nanoTime());
        }
    }

    /** Telly включается, когда ты кликаешь ПКМ быстро: от ACTIVATE_CPS кликов за последнюю секунду. */
    private boolean fastClicking() {
        long now = System.nanoTime();
        while (!clickTimes.isEmpty() && now - clickTimes.peekFirst() > 1000000000L) {
            clickTimes.removeFirst();
        }
        if (clickTimes.isEmpty()) return false;
        // последний клик не старше 0.4 с, иначе считаем, что ты перестал кликать
        if (now - clickTimes.peekLast() > 400000000L) return false;
        return clickTimes.size() >= ACTIVATE_CPS;
    }

    @SubscribeEvent
    public void onTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            beginTelly();
            return;
        }
        // END, а не START: к этому моменту клиент уже отправил серверу позицию и поворот
        // этого тика, поэтому то, что видим мы, совпадает с тем, что знает сервер.
        if (event.phase != TickEvent.Phase.END) return;

        try {
            tickEnd();
        } finally {
            endTelly(); // всегда возвращаем твой обзор
        }
    }

    private void tickEnd() {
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
        if (TELLY.isPressed()) {
            telly = !telly;
            player.addChatMessage(new ChatComponentText("AutoPlace Telly: " + (telly ? "ON" : "OFF")));
        }
        if (SIDE.isPressed()) {
            turnSide = -turnSide;
            player.addChatMessage(new ChatComponentText("Telly turn: " + (turnSide > 0 ? "RIGHT" : "LEFT")));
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

    // =====================================================================
    //                              TELLY
    // =====================================================================

    /** Начало тика: решаем, нужна ли подмена поворота, и подставляем служебный yaw/pitch. */
    private void beginTelly() {
        spoofing = false;
        Minecraft mc = Minecraft.getMinecraft();
        EntityPlayerSP p = mc.thePlayer;
        if (p == null || mc.theWorld == null) {
            blend = 0f;
            return;
        }

        ItemStack stack = p.getHeldItem();
        boolean armed = enabled && telly
                && mc.currentScreen == null
                && fastClicking()                  // работает, когда кликаешь ПКМ быстро (от 10 CPS)
                && !p.onGround                // только в прыжке
                && stack != null && stack.getItem() instanceof ItemBlock;

        camYaw = p.rotationYaw;
        camPitch = p.rotationPitch;

        if (armed) {
            if (blend <= 0f) {
                // новый прыжок: новая длительность разворота и новая точка прицеливания на грани
                entryTicks = 3 + rnd.nextInt(3);
                jitterU = (rnd.nextDouble() - 0.5) * 0.6;
                jitterV = (rnd.nextDouble() - 0.5) * 0.6;
            }
            blend = Math.min(1f, blend + 1f / entryTicks);
            computeAim(p);
        } else {
            blend = Math.max(0f, blend - 1f / 3f); // плавно возвращаемся к камере за ~3 тика
        }

        if (blend <= 0f) return;

        float e = blend * blend * (3f - 2f * blend);
        float yaw = camYaw + e * dYaw;
        float pitch = camPitch + e * dPitch;
        if (pitch > 90f) pitch = 90f;
        if (pitch < -90f) pitch = -90f;
        p.rotationYaw = yaw;
        p.rotationPitch = pitch;
        spoofing = true;
        applyKeys(mc, yaw);
    }

    /** Конец тика: возвращаем твой настоящий обзор. Камера не дёргается. */
    private void endTelly() {
        Minecraft mc = Minecraft.getMinecraft();
        restoreKeys(mc);
        if (!spoofing) return;
        spoofing = false;
        EntityPlayerSP p = mc.thePlayer;
        if (p == null) return;
        p.rotationYaw = camYaw;
        p.rotationPitch = camPitch;
        p.prevRotationYaw = camYaw;
        p.prevRotationPitch = camPitch;
    }

    /**
     * Куда смотреть: считаем блок под ногами на следующий тик и грань соседнего твёрдого блока,
     * по которой его можно поставить (сначала сзади по ходу движения, потом бока, потом снизу).
     * Из-за этого в прыжке персонаж разворачивается назад и вниз.
     */
    private void computeAim(EntityPlayerSP p) {
        Minecraft mc = Minecraft.getMinecraft();
        AxisAlignedBB bb = p.getEntityBoundingBox();

        Vec3 eye = p.getPositionEyes(1.0F);
        double ex = eye.xCoord + p.motionX;
        double ey = eye.yCoord + p.motionY;
        double ez = eye.zCoord + p.motionZ;

        int tx = MathHelper.floor_double(p.posX + p.motionX);
        int tz = MathHelper.floor_double(p.posZ + p.motionZ);
        int ty = MathHelper.floor_double(bb.minY + p.motionY) - 1;

        // направление движения по камере, приведённое к оси
        double rad = Math.toRadians(camYaw);
        double fx = -Math.sin(rad);
        double fz = Math.cos(rad);
        int ox = 0, oz = 0;
        if (Math.abs(fx) > Math.abs(fz)) ox = fx > 0 ? 1 : -1;
        else oz = fz > 0 ? 1 : -1;

        // кандидаты: {смещение соседа от цели x, y, z}; нормаль грани = -смещение
        int[][] neighbours = {
                {-ox, 0, -oz},      // сзади по ходу (передняя грань предыдущего блока)
                {oz, 0, ox},        // бок
                {-oz, 0, -ox},      // другой бок
                {0, -1, 0}          // снизу (верхняя грань)
        };

        BlockPos target = new BlockPos(tx, ty, tz);
        if (!mc.theWorld.isAirBlock(target)) return; // место занято - оставляем прежний прицел

        for (int[] n : neighbours) {
            BlockPos clicked = new BlockPos(tx + n[0], ty + n[1], tz + n[2]);
            if (!isSolid(mc, clicked)) continue;

            double nx = -n[0], ny = -n[1], nz = -n[2];
            // центр грани + разброс по грани
            double cx = clicked.getX() + 0.5 + 0.5 * nx;
            double cy = clicked.getY() + 0.5 + 0.5 * ny;
            double cz = clicked.getZ() + 0.5 + 0.5 * nz;
            if (ny != 0) {            // верхняя грань: разброс по двум горизонтальным осям
                cx += jitterU;
                cz += jitterV;
            } else {                  // боковая грань: вдоль грани и по высоте
                cx += Math.abs(nz) * jitterU;
                cz += Math.abs(nx) * jitterU;
                cy += jitterV;
            }

            double vx = cx - ex, vy = cy - ey, vz = cz - ez;
            double dist = Math.sqrt(vx * vx + vy * vy + vz * vz);
            if (dist > MAX_REACH - 0.3) continue;

            float yawAim = (float) Math.toDegrees(Math.atan2(-vx, vz));
            float pitchAim = (float) -Math.toDegrees(Math.atan2(vy, Math.sqrt(vx * vx + vz * vz)));

            float dy = MathHelper.wrapAngleTo180_float(yawAim - camYaw);
            // при развороте назад всегда крутимся в выбранную сторону (не "по короткому пути")
            if (Math.abs(dy) > 90f) {
                if (turnSide > 0 && dy < 0) dy += 360f;
                if (turnSide < 0 && dy > 0) dy -= 360f;
            }
            dYaw = dy;
            dPitch = pitchAim - camPitch;
            return;
        }
        // ничего подходящего - оставляем прошлые dYaw/dPitch
    }

    private boolean keysOverridden = false;

    private boolean realDown(KeyBinding k) {
        int c = k.getKeyCode();
        if (c == 0) return false;
        return c < 0 ? Mouse.isButtonDown(c + 100) : Keyboard.isKeyDown(c);
    }

    private void setKey(KeyBinding k, boolean down) {
        KeyBinding.setKeyBindState(k.getKeyCode(), down);
    }

    /**
     * Движение остаётся относительно твоей камеры, хотя служебный yaw смотрит назад:
     * нажатые тобой WASD переводятся в клавиши, нужные для служебного поворота (шагами по 45 градусов).
     */
    private void applyKeys(Minecraft mc, float botYaw) {
        GameSettings gs = mc.gameSettings;
        float s = (realDown(gs.keyBindLeft) ? 1f : 0f) - (realDown(gs.keyBindRight) ? 1f : 0f);
        float f = (realDown(gs.keyBindForward) ? 1f : 0f) - (realDown(gs.keyBindBack) ? 1f : 0f);
        double d = Math.toRadians(camYaw - botYaw);
        double cos = Math.cos(d), sin = Math.sin(d);
        double ns = s * cos - f * sin;
        double nf = s * sin + f * cos;
        setKey(gs.keyBindForward, nf > 0.38);
        setKey(gs.keyBindBack, nf < -0.38);
        setKey(gs.keyBindLeft, ns > 0.38);
        setKey(gs.keyBindRight, ns < -0.38);
        keysOverridden = true;
    }

    private void restoreKeys(Minecraft mc) {
        if (!keysOverridden) return;
        keysOverridden = false;
        GameSettings gs = mc.gameSettings;
        setKey(gs.keyBindForward, realDown(gs.keyBindForward));
        setKey(gs.keyBindBack, realDown(gs.keyBindBack));
        setKey(gs.keyBindLeft, realDown(gs.keyBindLeft));
        setKey(gs.keyBindRight, realDown(gs.keyBindRight));
    }

    // =====================================================================
    //                       Постановка блоков (как было)
    // =====================================================================

    /**
     * Ставим блок, когда игрок на последних пикселях текущего блока.
     * Один блок за раз, с небольшой паузой.
     * Блок ставится ТОЛЬКО туда, куда реально смотрит прицел: грань и точка клика берутся
     * из луча взгляда, поэтому сервер видит то же самое и не отменяет установку (меньше призрачных блоков).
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

        // Луч взгляда ровно так, как его посчитает сервер (поворот этого тика)
        MovingObjectPosition mop = player.rayTrace(MAX_REACH, 1.0F);
        if (mop == null || mop.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) {
            return; // прицел не на блоке - ничего не ставим
        }

        EnumFacing face = mop.sideHit;
        if (face == EnumFacing.DOWN) return; // по нижней грани не кликаем (как и раньше)

        BlockPos clicked = mop.getBlockPos();
        BlockPos target = clicked.offset(face);

        // Кликаем по твёрдому блоку, ставим в пустое место
        if (!isSolid(mc, clicked)) return;
        if (!mc.theWorld.isAirBlock(target)) return;

        // Место установки - под ногами, не глубже CLUTCH_DEPTH
        int ty = target.getY();
        if (ty > floorY - 1 || ty < floorY - CLUTCH_DEPTH) return;

        // ... и в пределах хитбокса игрока по X/Z (как и раньше)
        int minBX = MathHelper.floor_double(aabb.minX + dx) - 1;
        int maxBX = MathHelper.floor_double(aabb.maxX + dx) + 1;
        int minBZ = MathHelper.floor_double(aabb.minZ + dz) - 1;
        int maxBZ = MathHelper.floor_double(aabb.maxZ + dz) + 1;
        int tx = target.getX();
        int tz = target.getZ();
        if (tx < minBX || tx > maxBX || tz < minBZ || tz > maxBZ) return;

        if (click(mc, player, stack, clicked, face, mop.hitVec)) {
            // Один блок за раз + случайная пауза и новый порог для следующего раза
            if (telly) {
                // Telly: случайный CPS от MIN_CPS до MAX_CPS
                double cps = MIN_CPS + rnd.nextDouble() * (MAX_CPS - MIN_CPS);
                nextPlaceAt = now + (long) (1000000000.0 / cps);
            } else {
                nextPlaceAt = now + (90L + rnd.nextInt(80)) * 1000000L;
            }
            edgeThreshold = 0.07 + rnd.nextDouble() * 0.05;
        }
    }

    private boolean isSolid(Minecraft mc, BlockPos pos) {
        IBlockState state = mc.theWorld.getBlockState(pos);
        return state.getBlock().getMaterial().isSolid();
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
