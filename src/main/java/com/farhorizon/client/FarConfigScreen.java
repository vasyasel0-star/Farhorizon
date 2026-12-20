package com.farhorizon.client;

import com.farhorizon.FarConfig;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.common.ForgeConfigSpec;

/** Настройки Far Horizon на русском. Страницы переключаются кнопками сверху, у каждой настройки есть подсказка при наведении. */
public final class FarConfigScreen extends Screen {
    private static final String[] PAGES = {"Основное", "Загрузка LOD", "Производительность", "Шейдеры и вид"};
    private static int page = 0;

    private final Screen parent;

    public FarConfigScreen(Screen parent) {
        super(Component.literal("Far Horizon: настройки дальней земли"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int gap = 6;
        int w = Math.min(200, (this.width - 20 - gap) / 2);
        int xl = this.width / 2 - w - gap / 2;
        int xr = this.width / 2 + gap / 2;
        int full = w * 2 + gap;

        // вкладки
        int tw = (full - gap * 3) / 4;
        for (int i = 0; i < PAGES.length; i++) {
            final int idx = i;
            Button b = Button.builder(Component.literal(PAGES[i]), btn -> {
                page = idx;
                rebuildWidgets();
            }).bounds(xl + i * (tw + gap), 30, tw, 20).build();
            b.active = i != page;
            addRenderableWidget(b);
        }

        int y = 60, step = 24;
        switch (page) {
            case 0 -> {
                addRenderableWidget(toggle(xl, y, w, "Мод включён", FarConfig.ENABLED,
                        "Главный выключатель дальней земли (LOD). Отсечение существ включается отдельно."));
                addRenderableWidget(new IntSlider(xr, y, w, "Дальность LOD", " чанков", 16, 1024, 16, FarConfig.FAR_DISTANCE,
                        "Как далеко рисуется LOD. 1 чанк = 16 блоков, 1024 чанка = 16384 блока. Каждые вдвое большую дальность добавляется ещё одна полоса, "
                                + "более грубая. Далёкие полосы почти ничего не стоят по FPS. Применяется через пару секунд."));
                y += step;
                addRenderableWidget(new IntSlider(xl, y, w, "Радиус чёткой полосы", " блоков", 32, 256, 16, FarConfig.LOD_BASE_RADIUS,
                        "До какого расстояния LOD самый чёткий (клетки по 1 блоку). Дальше полосы идут вдвое грубее: при 128 это "
                                + "128 / 256 / 512 / 1024 блоков с клетками 1 / 2 / 4 / 8 блоков и так далее."));
                addRenderableWidget(new IntSlider(xr, y, w, "Блочных уровней", "", 0, 8, 1, FarConfig.BLOCKY_LEVELS,
                        "Сколько ближних полос рисуются настоящими блочными столбиками (плоский верх, вертикальные стены, тени граней как у блоков). "
                                + "Остальные полосы гладкие. 4 = все полосы до клетки в 8 блоков блочные. 0 = всё гладкое (быстрее)."));
                y += step;
                addRenderableWidget(new IntSlider(xl, y, w, "Размер сетки", "", 128, 512, 32, FarConfig.GRID_SIZE,
                        "Размер текстуры карты на каждый уровень. Чем больше, тем шире запас подгрузки вокруг видимой полосы "
                                + "(LOD успевает прогрузиться до того, как попадёт в кадр) и тем больше видеопамяти. Менять только при проблемах."));
                addRenderableWidget(toggle(xr, y, w, "Заполнять пустоты", FarConfig.FILL_GAPS,
                        "Показывать LOD там, где ванильные чанки ещё не построены (быстрый полёт, телепорт, вход в мир), вместо пустого неба."));
            }
            case 1 -> {
                boolean can = FarPreload.available && FarClient.session() != null;
                Button pre = Button.builder(Component.literal(FarPreload.turbo
                                ? "Остановить прогрузку LOD"
                                : "Прогрузить LOD (постой на месте минут 5)"), btn -> {
                    FarPreload.turbo = !FarPreload.turbo;
                    if (FarPreload.turbo) {
                        FarPreload.genDone = false;
                        FarPreload.genProgress = 0f;
                    }
                    rebuildWidgets();
                }).bounds(xl, y, full, 20).build();
                pre.active = can;
                pre.setTooltip(Tooltip.create(Component.literal(can
                        ? "Ускоренная прогрузка ТОЛЬКО LOD: читает сохранение мира и достраивает дальнюю землю по сиду на полной скорости. "
                        + "Настоящие чанки не загружаются и не генерируются. Просто стой на месте: прогресс виден в углу экрана, режим выключится сам."
                        : "Доступно только в одиночной игре, когда ты находишься в мире.")));
                addRenderableWidget(pre);
                y += step + 4;
                addRenderableWidget(toggle(xl, y, w, "Достраивать по сиду", FarConfig.GENERATE_FROM_SEED,
                        "Строит примерный LOD по сиду мира с помощью генератора (чанки при этом НЕ генерируются). Благодаря этому LOD виден в новом мире "
                                + "и далеко за исследованной областью. Настоящие чанки потом заменяют примерные данные."));
                addRenderableWidget(toggle(xr, y, w, "Читать сохранение", FarConfig.READ_SAVED_CHUNKS,
                        "Читать настоящий рельеф уже созданных, но выгруженных чанков прямо из файлов мира (без загрузки чанков)."));
                y += step;
                addRenderableWidget(toggle(xl, y, w, "Кэш на диске", FarConfig.DISK_CACHE,
                        "Сохранять LOD на диск (папка farhorizon в папке игры), чтобы в следующий раз даль была видна сразу. У каждого мира свой кэш."));
                addRenderableWidget(new IntSlider(xr, y, w, "Чтений сохранения", " /с", 10, 5000, 50, FarConfig.SAVE_READS_PER_SEC,
                        "Максимум чанков в секунду, читаемых из сохранения в обычном режиме. Меньше = меньше мешает загрузке настоящих чанков. "
                                + "Кнопка «Прогрузить LOD» эту границу снимает."));
                y += step + 4;
                Button wipe = Button.builder(Component.literal("Сбросить LOD этого мира"), btn -> {
                    FarClient.wipeCurrentWorld();
                    rebuildWidgets();
                }).bounds(xl, y, full, 20).build();
                wipe.active = FarClient.session() != null;
                wipe.setTooltip(Tooltip.create(Component.literal(
                        "Удаляет сохранённый LOD текущего мира и строит его заново. Помогает, если остались неверные LOD (например, от старой версии мода).")));
                addRenderableWidget(wipe);
            }
            case 2 -> {
                addRenderableWidget(toggle(xl, y, w, "Отсечение по взгляду", FarConfig.FRUSTUM_CULLING,
                        "Не рисовать участки земли вне поля зрения, под ванильными чанками и дальше предела. Сильно экономит FPS."));
                addRenderableWidget(new IntSlider(xr, y, w, "Бюджет сканирования", " мс", 1, 10, 1, FarConfig.SCAN_BUDGET_MS,
                        "Сколько миллисекунд за тик главный поток тратит на разбор загруженных чанков в LOD. Меньше = плавнее игра при быстром полёте, "
                                + "но LOD вокруг игрока обновляется медленнее."));
                y += step;
                addRenderableWidget(new IntSlider(xl, y, w, "Загрузка в видеокарту", "", 8, 256, 8, FarConfig.UPLOAD_ROWS,
                        "Сколько данных LOD отправляется в видеокарту за кадр. Меньше = плавнее кадры, дольше обновляется земля."));
                addRenderableWidget(new IntSlider(xr, y, w, "Клеток за проход", "", 500, 40000, 500, FarConfig.SAMPLES_PER_PASS,
                        "Сколько клеток LOD фоновый поток обрабатывает за проход (раз в 25 мс). Меньше = меньше нагрузка на процессор, медленнее заполнение горизонта."));
                y += step;
                addRenderableWidget(toggle(xl, y, w, "Отсечение существ", FarConfig.ENTITY_CULLING,
                        "Не рисовать существ, спрятанных за твёрдыми блоками (как мод Entity Culling). Экономит FPS на фермах и базах."));
                addRenderableWidget(new IntSlider(xr, y, w, "Дальность отсечения", " блоков", 16, 128, 8, FarConfig.ENTITY_CULL_RANGE,
                        "Существа дальше этого расстояния не проверяются на видимость и рисуются как обычно."));
                y += step;
                addRenderableWidget(new IntSlider(xl, y, w, "Перепроверка существ", " тиков", 1, 20, 1, FarConfig.ENTITY_CULL_INTERVAL,
                        "Как часто перепроверяется, видно ли существо. Меньше = реже появляются из ниоткуда, но больше нагрузка."));
                addRenderableWidget(new IntSlider(xr, y, w, "Нагрузка на процессор", " %", 10, 100, 5, FarConfig.CPU_PERCENT,
                        "Сколько времени каждый фоновый поток LOD занят работой. Меньше = процессор свободнее, но LOD строится медленнее. "
                                + "Кнопка «Прогрузить LOD» это ограничение снимает."));
                y += step;
                addRenderableWidget(toggle(xl, y, w, "Авто-снижение нагрузки", FarConfig.ADAPTIVE_LOAD,
                        "Если FPS заметно падает, мод сам притормаживает фоновую работу и возвращает её, когда кадры восстановились."));
                addRenderableWidget(toggle(xr, y, w, "Убрать туман", FarConfig.DISABLE_FOG,
                        "Убирает туман на краю ванильных чанков и на краю LOD. Под водой, в лаве и при слепоте туман остаётся."));
            }
            default -> {
                addRenderableWidget(toggle(xl, y, w, "Совместимость с шейдерами", FarConfig.SHADER_COMPAT,
                        "Рисовать LOD при включённом шейдерпаке (Oculus/Iris). Вид зависит от пака. Если выглядит плохо, выключи: тогда с шейдерами LOD не рисуется."));
                addRenderableWidget(toggle(xr, y, w, "Сжатие глубины (шейдеры)", FarConfig.DEPTH_COMPRESS,
                        "Работает только в режиме «В буфер шейдеров»: сжимает расстояние LOD в буфере глубины в диапазон, который шейдерпак ещё считает землёй. "
                                + "Выключи, если тени или туман выглядят неправильно."));
                y += step;
                addRenderableWidget(new IntSlider(xl, y, w, "Начало тумана", " %", 0, 95, 5, FarConfig.FOG_START,
                        "С какого процента дальности начинается туман на краю LOD (дальний край плавно уходит в небо)."));
                addRenderableWidget(new IntSlider(xr, y, w, "Заход под ваниль", " чанков", 0, 4, 1, FarConfig.VANILLA_OVERLAP,
                        "Сколько чанков LOD заходит под ванильные чанки. Убирает щель на стыке с настоящими чанками."));
                y += step;
                CycleButton<Integer> mode = CycleButton.<Integer>builder(v -> Component.literal(v == 0 ? "Поверх шейдеров" : "В буфер шейдеров"))
                        .withValues(java.util.List.of(0, 1))
                        .withInitialValue(FarConfig.SHADER_MODE.get())
                        .create(xr, y, w, 20, Component.literal("Режим с шейдерами"), (btn, val) -> FarConfig.SHADER_MODE.set(val));
                mode.setTooltip(Tooltip.create(Component.literal(
                        "Поверх шейдеров (рекомендуется): LOD рисуется отдельно и накладывается на готовую картинку, шейдерпак его не размывает, "
                                + "не затуманивает и не «копирует». В буфер шейдеров: LOD рисуется как обычная земля внутри пака (тогда пак применяет к нему "
                                + "своё размытие и туман). Если в первом режиме что-то ломается, попробуй второй.")));
                addRenderableWidget(mode);
                y += step;
                addRenderableWidget(new IntSlider(xl, y, w, "Смещение высоты", " блоков", 0, 8, 1, FarConfig.HEIGHT_BIAS,
                        "На сколько блоков LOD опущен вниз, чтобы не мерцать с настоящими чанками. Больше = стык незаметнее, но дальняя земля «проваливается»."));
            }
        }

        addRenderableWidget(Button.builder(Component.literal("Готово"), b -> onClose())
                .bounds(this.width / 2 - 100, this.height - 28, 200, 20).build());
    }

    private static CycleButton<Boolean> toggle(int x, int y, int w, String label, ForgeConfigSpec.BooleanValue cfg, String tip) {
        CycleButton<Boolean> b = CycleButton.booleanBuilder(Component.literal("Вкл"), Component.literal("Выкл"))
                .withInitialValue(cfg.get())
                .create(x, y, w, 20, Component.literal(label), (btn, val) -> cfg.set(val));
        b.setTooltip(Tooltip.create(Component.literal(tip)));
        return b;
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        this.renderBackground(g);
        g.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);
        if (page == 0) {
            g.drawCenteredString(this.font, Component.literal("Наведи курсор на настройку, чтобы увидеть, за что она отвечает."),
                    this.width / 2, this.height - 44, 0xAAAAAA);
        }
        if (page == 1) {
            int y = 60 + 24 + 4 + 24 + 4 + 24 + 6 + 20;
            boolean on = FarPreload.turbo;
            g.drawCenteredString(this.font, Component.literal(on
                    ? "Идёт прогрузка LOD. Не двигайся, процент виден в углу экрана."
                    : (FarPreload.available ? "Прогрузка LOD выключена." : "Прогрузка доступна только в одиночной игре в мире.")),
                    this.width / 2, y, on ? 0x55FF55 : 0xAAAAAA);
            if (FarPreload.available) {
                g.drawCenteredString(this.font, Component.literal("Дострой по сиду: " + Math.round(FarPreload.genProgress * 100f)
                        + "%   |   в очереди чтения сохранения: " + FarPreload.saveQueue), this.width / 2, y + 12, 0xAAAAAA);
            }
        }
        super.render(g, mouseX, mouseY, partial);
    }

    @Override
    public void onClose() {
        FarConfig.SPEC.save();
        FarConfig.bake();
        if (this.minecraft != null) this.minecraft.setScreen(parent);
    }

    private static final class IntSlider extends AbstractSliderButton {
        private final String label, suffix;
        private final int min, max, step;
        private final ForgeConfigSpec.IntValue cfg;

        IntSlider(int x, int y, int w, String label, String suffix, int min, int max, int step, ForgeConfigSpec.IntValue cfg, String tip) {
            super(x, y, w, 20, Component.empty(), (double) (cfg.get() - min) / (max - min));
            this.label = label;
            this.suffix = suffix;
            this.min = min;
            this.max = max;
            this.step = step;
            this.cfg = cfg;
            setTooltip(Tooltip.create(Component.literal(tip)));
            updateMessage();
        }

        private int current() {
            int v = min + (int) Math.round(this.value * (max - min) / step) * step;
            return Math.max(min, Math.min(max, v));
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.literal(label + ": " + current() + suffix));
        }

        @Override
        protected void applyValue() {
            cfg.set(current());
        }
    }
}
