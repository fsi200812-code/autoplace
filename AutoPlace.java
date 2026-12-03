
package com.heldd88.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.AxisAlignedBB;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.client.registry.ClientRegistry;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;

import java.util.ArrayDeque;
import java.util.Deque;

@Mod(modid = HeldD88.MODID, name = "heldD88 Client",
     version = "1.0.0", clientSideOnly = true)
public class HeldD88 {

    public static final String MODID = "heldd88";

    private final Minecraft mc = Minecraft.getMinecraft();

    private KeyBinding toggleHud;
    private KeyBinding toggleHitboxes;
    private KeyBinding toggleFullbright;
    private KeyBinding cycleTime;

    private boolean hud = true;
    private boolean hitboxes = false;
    private boolean fullbright = false;

    private float oldGamma = 1.0F;

    private final Deque<Long> leftClicks = new ArrayDeque<Long>();
    private final Deque<Long> rightClicks = new ArrayDeque<Long>();

    private boolean leftWasDown;
    private boolean rightWasDown;

    private long fixedWorldTime = 6000L;
    private int timeMode = 0;

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {

        toggleHud = new KeyBinding(
            "heldD88: Toggle HUD",
            Keyboard.KEY_F6,
            "heldD88 Client"
        );

        toggleHitboxes = new KeyBinding(
            "heldD88: Toggle Hitboxes",
            Keyboard.KEY_F7,
            "heldD88 Client"
        );

        toggleFullbright = new KeyBinding(
            "heldD88: Toggle Fullbright",
            Keyboard.KEY_F8,
            "heldD88 Client"
        );

        cycleTime = new KeyBinding(
            "heldD88: Change Time",
            Keyboard.KEY_F9,
            "heldD88 Client"
        );

        ClientRegistry.registerKeyBinding(toggleHud);
        ClientRegistry.registerKeyBinding(toggleHitboxes);
        ClientRegistry.registerKeyBinding(toggleFullbright);
        ClientRegistry.registerKeyBinding(cycleTime);

        MinecraftForge.EVENT_BUS.register(this);
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {

        if (event.phase != TickEvent.Phase.END ||
            mc.thePlayer == null) return;

        while (toggleHud.isPressed()) {
            hud = !hud;
        }

        while (toggleHitboxes.isPressed()) {
            hitboxes = !hitboxes;
        }

        while (toggleFullbright.isPressed()) {
            fullbright = !fullbright;

            if (fullbright) {
                oldGamma = mc.gameSettings.gammaSetting;
                mc.gameSettings.gammaSetting = 100.0F;
            } else {
                mc.gameSettings.gammaSetting = oldGamma;
            }
        }

        while (cycleTime.isPressed()) {
            timeMode = (timeMode + 1) % 4;

            if (timeMode == 1) fixedWorldTime = 6000L;
            if (timeMode == 2) fixedWorldTime = 18000L;
            if (timeMode == 3) fixedWorldTime = 0L;
        }

        if (fullbright) {
            mc.gameSettings.gammaSetting = 100.0F;
        }

        if (timeMode != 0 && mc.theWorld != null) {
            mc.theWorld.setWorldTime(fixedWorldTime);
        }

        long now = System.currentTimeMillis();

        boolean l = Mouse.isButtonDown(0);
        boolean r = Mouse.isButtonDown(1);

        if (l && !leftWasDown) leftClicks.addLast(now);
        if (r && !rightWasDown) rightClicks.addLast(now);

        leftWasDown = l;
        rightWasDown = r;

        trimClicks(leftClicks, now);
        trimClicks(rightClicks, now);
    }

    private void trimClicks(Deque<Long> clicks, long now) {
        while (!clicks.isEmpty() &&
               now - clicks.peekFirst() > 1000L) {
            clicks.removeFirst();
        }
    }

    @SubscribeEvent
    public void onHud(RenderGameOverlayEvent.Post event) {

        if (!hud ||
            event.type != RenderGameOverlayEvent.ElementType.ALL ||
            mc.thePlayer == null) return;

        int x = 8;
        int y = 8;
        int line = 11;

        mc.fontRendererObj.drawStringWithShadow(
            "heldD88", x, y, 0x55FFFF
        );
        y += line + 2;

        mc.fontRendererObj.drawStringWithShadow(
            "FPS: " + Minecraft.getDebugFPS(),
            x, y, 0xFFFFFF
        );
        y += line;

        int ping = -1;

        if (mc.getNetHandler() != null &&
            mc.getNetHandler().getPlayerInfo(
                mc.thePlayer.getUniqueID()
            ) != null) {

            ping = mc.getNetHandler().getPlayerInfo(
                mc.thePlayer.getUniqueID()
            ).getResponseTime();
        }

        mc.fontRendererObj.drawStringWithShadow(
            "Ping: " + (ping < 0 ? "--" : ping + " ms"),
            x, y, 0xFFFFFF
        );
        y += line;

        mc.fontRendererObj.drawStringWithShadow(
            "LMB: " + leftClicks.size() +
            " CPS  RMB: " + rightClicks.size() + " CPS",
            x, y, 0xFFFFFF
        );

        int kx = 8;
        int ky = event.resolution.getScaledHeight() - 48;

        drawKey("W", kx + 20, ky);
        drawKey("A", kx, ky + 12);
        drawKey("S", kx + 20, ky + 12);
        drawKey("D", kx + 40, ky + 12);
        drawKey("J", kx + 20, ky + 24);

        mc.fontRendererObj.drawStringWithShadow(
            "heldD88 HUD", x, ky - 12, 0x55FFFF
        );
    }

    private void drawKey(String key, int x, int y) {

        int color = isKeyPressed(key)
            ? 0xAA55FFFF
            : 0xAA222222;

        mc.fontRendererObj.drawStringWithShadow(
            "[" + key + "]", x, y, color
        );
    }

    private boolean isKeyPressed(String key) {

        if ("W".equals(key))
            return Keyboard.isKeyDown(Keyboard.KEY_W);

        if ("A".equals(key))
            return Keyboard.isKeyDown(Keyboard.KEY_A);

        if ("S".equals(key))
            return Keyboard.isKeyDown(Keyboard.KEY_S);

        if ("D".equals(key))
            return Keyboard.isKeyDown(Keyboard.KEY_D);

        return Mouse.isButtonDown(0);
    }

    @SubscribeEvent
    public void onRenderWorld(RenderWorldLastEvent event) {

        if (!hitboxes ||
            mc.theWorld == null ||
            mc.thePlayer == null) return;

        GL11.glPushAttrib(
            GL11.GL_ENABLE_BIT |
            GL11.GL_LINE_BIT |
            GL11.GL_COLOR_BUFFER_BIT
        );

        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glLineWidth(1.5F);
        GL11.glColor4f(1.0F, 0.25F, 0.25F, 1.0F);

        double px = mc.getRenderManager().viewerPosX;
        double py = mc.getRenderManager().viewerPosY;
        double pz = mc.getRenderManager().viewerPosZ;

        for (Object obj : mc.theWorld.playerEntities) {

            EntityPlayer player = (EntityPlayer) obj;

            if (player == mc.thePlayer || player.isDead)
                continue;

            double ix = player.lastTickPosX +
                (player.posX - player.lastTickPosX) *
                event.partialTicks;

            double iy = player.lastTickPosY +
                (player.posY - player.lastTickPosY) *
                event.partialTicks;

            double iz = player.lastTickPosZ +
                (player.posZ - player.lastTickPosZ) *
                event.partialTicks;

            AxisAlignedBB bb = player.getEntityBoundingBox().offset(
                ix - player.posX - px,
                iy - player.posY - py,
                iz - player.posZ - pz
            );

            drawBox(bb);
        }

        GL11.glPopAttrib();
    }

    private void drawBox(AxisAlignedBB b) {

        GL11.glBegin(GL11.GL_LINES);

        edge(b.minX,b.minY,b.minZ,b.maxX,b.minY,b.minZ);
        edge(b.maxX,b.minY,b.minZ,b.maxX,b.minY,b.maxZ);
        edge(b.maxX,b.minY,b.maxZ,b.minX,b.minY,b.maxZ);
        edge(b.minX,b.minY,b.maxZ,b.minX,b.minY,b.minZ);

        edge(b.minX,b.maxY,b.minZ,b.maxX,b.maxY,b.minZ);
        edge(b.maxX,b.maxY,b.minZ,b.maxX,b.maxY,b.maxZ);
        edge(b.maxX,b.maxY,b.maxZ,b.minX,b.maxY,b.maxZ);
        edge(b.minX,b.maxY,b.maxZ,b.minX,b.maxY,b.minZ);

        edge(b.minX,b.minY,b.minZ,b.minX,b.maxY,b.minZ);
        edge(b.maxX,b.minY,b.minZ,b.maxX,b.maxY,b.minZ);
        edge(b.maxX,b.minY,b.maxZ,b.maxX,b.maxY,b.maxZ);
        edge(b.minX,b.minY,b.maxZ,b.minX,b.maxY,b.maxZ);

        GL11.glEnd();
    }

    private void edge(
        double x1, double y1, double z1,
        double x2, double y2, double z2
    ) {
        GL11.glVertex3d(x1,y1,z1);
        GL11.glVertex3d(x2,y2,z2);
    }
}
