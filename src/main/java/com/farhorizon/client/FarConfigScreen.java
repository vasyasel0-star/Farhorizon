package com.farhorizon.client;

import com.farhorizon.FarConfig;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraftforge.common.ForgeConfigSpec;

public final class FarConfigScreen extends Screen {
    private final Screen parent;

    public FarConfigScreen(Screen parent) {
        super(Component.literal("Far Horizon"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int w = 200, gap = 6;
        int xl = this.width / 2 - w - gap / 2;
        int xr = this.width / 2 + gap / 2;
        int y = 36, step = 24;

        addRenderableWidget(toggle(xl, y, w, "Enabled", FarConfig.ENABLED));
        addRenderableWidget(toggle(xr, y, w, "Frustum culling", FarConfig.FRUSTUM_CULLING));
        y += step;
        addRenderableWidget(new IntSlider(xl, y, w, "LOD distance (chunks)", 16, 256, 8, FarConfig.FAR_DISTANCE));
        addRenderableWidget(new IntSlider(xr, y, w, "Grid size", 128, 512, 32, FarConfig.GRID_SIZE));
        y += step;
        addRenderableWidget(new IntSlider(xl, y, w, "Fog start %", 0, 95, 5, FarConfig.FOG_START));
        addRenderableWidget(new IntSlider(xr, y, w, "Vanilla overlap (chunks)", 0, 4, 1, FarConfig.VANILLA_OVERLAP));
        y += step;
        addRenderableWidget(new IntSlider(xl, y, w, "Height bias (blocks)", 0, 8, 1, FarConfig.HEIGHT_BIAS));
        addRenderableWidget(new IntSlider(xr, y, w, "Samples per pass", 500, 40000, 500, FarConfig.SAMPLES_PER_PASS));
        y += step;
        addRenderableWidget(new IntSlider(xl, y, w, "Upload rows / frame", 8, 256, 8, FarConfig.UPLOAD_ROWS));
        addRenderableWidget(toggle(xr, y, w, "Read saved world chunks", FarConfig.READ_SAVED_CHUNKS));
        y += step;
        addRenderableWidget(toggle(xl, y, w, "Disk cache", FarConfig.DISK_CACHE));
        addRenderableWidget(toggle(xr, y, w, "Shader pack compat", FarConfig.SHADER_COMPAT));
        y += step;
        addRenderableWidget(toggle(xl, y, w, "Entity culling", FarConfig.ENTITY_CULLING));
        addRenderableWidget(new IntSlider(xr, y, w, "Entity cull range", 16, 128, 8, FarConfig.ENTITY_CULL_RANGE));
        y += step;
        addRenderableWidget(new IntSlider(xl, y, w, "Entity recheck (ticks)", 1, 20, 1, FarConfig.ENTITY_CULL_INTERVAL));
        addRenderableWidget(toggle(xr, y, w, "Fill gaps with LOD", FarConfig.FILL_GAPS));
        y += step;
        addRenderableWidget(new IntSlider(xl, y, w, "Scan budget (ms/tick)", 1, 10, 1, FarConfig.SCAN_BUDGET_MS));
        addRenderableWidget(new IntSlider(xr, y, w, "Save reads / sec", 10, 1000, 10, FarConfig.SAVE_READS_PER_SEC));
        y += step;
        addRenderableWidget(new IntSlider(xl, y, w, "Blocky LOD levels", 0, 8, 1, FarConfig.BLOCKY_LEVELS));
        addRenderableWidget(toggle(xr, y, w, "Shader depth compress", FarConfig.DEPTH_COMPRESS));
        y += step;
        addRenderableWidget(new IntSlider(xl, y, w, "Sharp band radius (blocks)", 32, 256, 16, FarConfig.LOD_BASE_RADIUS));

        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(this.width / 2 - 100, this.height - 28, 200, 20).build());
    }

    private static CycleButton<Boolean> toggle(int x, int y, int w, String label, ForgeConfigSpec.BooleanValue cfg) {
        return CycleButton.onOffBuilder(cfg.get())
                .create(x, y, w, 20, Component.literal(label), (btn, val) -> cfg.set(val));
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        this.renderBackground(g);
        g.drawCenteredString(this.font, this.title, this.width / 2, 14, 0xFFFFFF);
        g.drawCenteredString(this.font,
                Component.literal("Changing grid size / far distance rebuilds the LOD in a moment."),
                this.width / 2, 26, 0xAAAAAA);
        super.render(g, mouseX, mouseY, partial);
    }

    @Override
    public void onClose() {
        FarConfig.SPEC.save();
        FarConfig.bake();
        if (this.minecraft != null) this.minecraft.setScreen(parent);
    }

    private static final class IntSlider extends AbstractSliderButton {
        private final String label;
        private final int min, max, step;
        private final ForgeConfigSpec.IntValue cfg;

        IntSlider(int x, int y, int w, String label, int min, int max, int step, ForgeConfigSpec.IntValue cfg) {
            super(x, y, w, 20, Component.empty(), (double) (cfg.get() - min) / (max - min));
            this.label = label;
            this.min = min;
            this.max = max;
            this.step = step;
            this.cfg = cfg;
            updateMessage();
        }

        private int current() {
            int v = min + (int) Math.round(this.value * (max - min) / step) * step;
            return Math.max(min, Math.min(max, v));
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.literal(label + ": " + current()));
        }

        @Override
        protected void applyValue() {
            cfg.set(current());
        }
    }
}
