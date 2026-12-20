package com.farhorizon;

import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.event.config.ModConfigEvent;

/**
 * Клиентский конфиг: config/farhorizon-client.toml. Также настраивается в игре: Моды -> Far Horizon -> Настроить.
 * Worker/render threads read the volatile "baked" fields below, never the ForgeConfigSpec values directly.
 */
public final class FarConfig {
    public static final ForgeConfigSpec SPEC;
    public static final ForgeConfigSpec.BooleanValue ENABLED;
    public static final ForgeConfigSpec.IntValue FAR_DISTANCE;
    public static final ForgeConfigSpec.IntValue GRID_SIZE;
    public static final ForgeConfigSpec.IntValue LOD_BASE_RADIUS;
    public static final ForgeConfigSpec.BooleanValue FRUSTUM_CULLING;
    public static final ForgeConfigSpec.IntValue HEIGHT_BIAS;
    public static final ForgeConfigSpec.IntValue FOG_START;
    public static final ForgeConfigSpec.IntValue VANILLA_OVERLAP;
    public static final ForgeConfigSpec.BooleanValue READ_SAVED_CHUNKS;
    public static final ForgeConfigSpec.BooleanValue GENERATE_FROM_SEED;
    public static final ForgeConfigSpec.BooleanValue DISK_CACHE;
    public static final ForgeConfigSpec.IntValue SAMPLES_PER_PASS;
    public static final ForgeConfigSpec.IntValue UPLOAD_ROWS;
    public static final ForgeConfigSpec.BooleanValue SHADER_COMPAT;
    public static final ForgeConfigSpec.BooleanValue ENTITY_CULLING;
    public static final ForgeConfigSpec.IntValue ENTITY_CULL_RANGE;
    public static final ForgeConfigSpec.IntValue ENTITY_CULL_INTERVAL;
    public static final ForgeConfigSpec.BooleanValue FILL_GAPS;
    public static final ForgeConfigSpec.IntValue BLOCKY_LEVELS;
    public static final ForgeConfigSpec.BooleanValue DEPTH_COMPRESS;
    public static final ForgeConfigSpec.IntValue SHADER_MODE;
    public static final ForgeConfigSpec.IntValue SCAN_BUDGET_MS;
    public static final ForgeConfigSpec.IntValue SAVE_READS_PER_SEC;
    public static final ForgeConfigSpec.IntValue LOD_THREADS;
    public static final ForgeConfigSpec.IntValue CPU_PERCENT;
    public static final ForgeConfigSpec.BooleanValue ADAPTIVE_LOAD;
    public static final ForgeConfigSpec.BooleanValue DISABLE_FOG;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        ENABLED = b.comment("Главный выключатель дальней земли (LOD). Отсечение сущностей включается отдельно.")
                .define("enabled", true);
        FAR_DISTANCE = b.comment("Как далеко рисуется LOD, в чанках (1 чанк = 16 блоков). 1024 чанка = 16384 блока.")
                .defineInRange("lodRangeChunks", 256, 16, 1024);
        LOD_BASE_RADIUS = b.comment("Радиус самой чёткой полосы LOD в блоках (клетки по 1 блоку). Каждая следующая полоса вдвое дальше и вдвое грубее: "
                        + "при 128 это 1 блок до 128, 2 блока до 256, 4 блока до 512, 8 блоков до 1024 и так далее.")
                .defineInRange("lodSharpRadius", 192, 32, 256);
        GRID_SIZE = b.comment("Размер текстуры карты на каждый уровень LOD (кратно 32). Больше = больше запас подгрузки вокруг игрока, но больше видеопамяти.")
                .defineInRange("gridSize", 512, 128, 512);
        FRUSTUM_CULLING = b.comment("Не рисовать участки земли вне поля зрения, под ванильными чанками и дальше предела.")
                .define("frustumCulling", true);
        HEIGHT_BIAS = b.comment("На сколько блоков LOD опущен вниз, чтобы не мерцать (z-fighting) с ванильными чанками.")
                .defineInRange("heightBias", 2, 0, 8);
        FOG_START = b.comment("С какого процента дальности начинается туман на краю LOD.")
                .defineInRange("fogStartPercent", 70, 0, 95);
        VANILLA_OVERLAP = b.comment("Сколько чанков LOD заходит под ванильные чанки (убирает щель на стыке).")
                .defineInRange("vanillaOverlapChunks", 1, 0, 4);
        READ_SAVED_CHUNKS = b.comment("Одиночная игра: читать настоящий рельеф выгруженных чанков из сохранения мира (чанки не загружаются и не генерируются).")
                .define("readSavedChunks", true);
        GENERATE_FROM_SEED = b.comment("Одиночная игра: строить примерный LOD по сиду мира с помощью генератора (чанки при этом НЕ генерируются). "
                        + "Благодаря этому LOD виден в новом мире и далеко за исследованной областью. Настоящие чанки потом заменяют примерные данные.")
                .define("generateFromSeed", true);
        DISK_CACHE = b.comment("Хранить LOD на диске (.minecraft/farhorizon/...), чтобы в следующий раз даль была видна сразу.")
                .define("diskCache", true);
        SAMPLES_PER_PASS = b.comment("Сколько клеток LOD обрабатывается за проход фонового потока (раз в 25 мс). Меньше = меньше нагрузка на процессор, медленнее заполнение.")
                .defineInRange("samplesPerPass", 16000, 500, 40000);
        UPLOAD_ROWS = b.comment("Бюджет загрузки в видеокарту за кадр (в строках текстуры на уровень). Меньше = плавнее кадры, дольше обновляется земля.")
                .defineInRange("uploadRowsPerFrame", 96, 8, 256);
        SHADER_COMPAT = b.comment("Рисовать LOD при включённом шейдерпаке (Oculus/Iris). Вид зависит от пака. Если выглядит плохо, выключи: тогда LOD с шейдерами не рисуется.")
                .define("shaderCompat", true);
        ENTITY_CULLING = b.comment("Не рисовать существ, спрятанных за твёрдыми блоками (как мод Entity Culling).")
                .define("entityCulling", true);
        ENTITY_CULL_RANGE = b.comment("Существа дальше этого расстояния (в блоках) не проверяются и рисуются как обычно.")
                .defineInRange("entityCullRange", 64, 16, 128);
        ENTITY_CULL_INTERVAL = b.comment("Как часто (в тиках) перепроверяется видимость существа. Меньше = реже появление из ниоткуда, но больше нагрузка.")
                .defineInRange("entityCullInterval", 3, 1, 20);
        FILL_GAPS = b.comment("Показывать LOD там, где ванильные чанки ещё не построены (быстрый полёт, телепорт, вход в мир), вместо пустого неба.")
                .define("fillGaps", true);
        BLOCKY_LEVELS = b.comment("Сколько ближних уровней LOD рисуется настоящими блочными столбиками (плоский верх и вертикальные стены). "
                        + "Уровень 0 = клетки по 1 блоку, 1 = по 2, 2 = по 4 и так далее. Дальше LOD гладкий. 0 = всё гладкое.")
                .defineInRange("blockyLevelCount", 3, 0, 8);
        DEPTH_COMPRESS = b.comment("Шейдеры: сжимать расстояние LOD в буфере глубины в диапазон, который шейдерпак ещё считает землёй "
                        + "(иначе туман или размытие пака стирает дальний LOD). Выключи, если тени или туман выглядят неправильно.")
                .define("shaderDepthCompress", true);
        SHADER_MODE = b.comment("Режим LOD с шейдерами. 0 = поверх шейдеров: LOD рисуется отдельно и накладывается на готовую картинку, "
                        + "шейдерпак его не размывает и не затуманивает (рекомендуется). 1 = в буфер шейдерпака, как обычная земля.")
                .defineInRange("shaderMode", 0, 0, 1);
        SCAN_BUDGET_MS = b.comment("Максимум миллисекунд за тик, которые главный поток тратит на разбор загруженных чанков в LOD.")
                .defineInRange("scanBudgetMs", 2, 1, 10);
        SAVE_READS_PER_SEC = b.comment("Одиночная игра: максимум чанков в секунду, читаемых из сохранения для LOD. Меньше = меньше мешает загрузке настоящих чанков. "
                        + "Режим «Прогрузить LOD» эту границу снимает.")
                .defineInRange("saveReadsPerSec", 300, 10, 5000);
        DISABLE_FOG = b.comment("Убрать туман на краю ванильных чанков и на краю LOD (под водой, в лаве и при слепоте туман остаётся).")
                .define("disableFog", true);
        CPU_PERCENT = b.comment("Сколько времени (в процентах) каждый фоновый поток LOD может быть занят. Остальное он спит. Меньше = меньше нагрузка на процессор, дольше строится LOD. Кнопка «Прогрузить LOD» это ограничение снимает.")
                .defineInRange("cpuPercent", 40, 10, 100);
        ADAPTIVE_LOAD = b.comment("Сам снижать фоновую нагрузку, когда FPS заметно падает (и возвращать, когда FPS восстанавливается).")
                .define("adaptiveLoad", true);
        LOD_THREADS = b.comment("Сколько потоков строит LOD по сиду мира (0 = автоматически: половина ядер процессора, от 2 до 6). Больше = быстрее прогрузка, но выше нагрузка на процессор.")
                .defineInRange("lodThreads", 0, 0, 12);
        SPEC = b.build();
    }

    // baked values (safe defaults before the config is loaded)
    public static volatile boolean disableFog = true, adaptiveLoad = true, enabled = true, frustumCulling = true, readSavedChunks = true, diskCache = true,
            shaderCompat = true, entityCulling = true, fillGaps = true, shaderDepthCompress = true, generateFromSeed = true;
    public static volatile int farDistance = 256, lodBaseRadius = 192, gridSize = 256, heightBias = 2, fogStart = 70,
            vanillaOverlap = 1, samplesPerPass = 16000, uploadRows = 96, lodThreads = 0, cpuPercent = 40, entityCullRange = 64, entityCullInterval = 3,
            scanBudgetMs = 2, saveReadsPerSec = 300, blockyLevels = 3, shaderMode = 0;

    private FarConfig() {}

    public static void onConfig(ModConfigEvent e) {
        if (e.getConfig().getSpec() == SPEC) bake();
    }

    public static void bake() {
        try {
            enabled = ENABLED.get();
            farDistance = FAR_DISTANCE.get();
            lodBaseRadius = LOD_BASE_RADIUS.get();
            gridSize = GRID_SIZE.get();
            frustumCulling = FRUSTUM_CULLING.get();
            heightBias = HEIGHT_BIAS.get();
            fogStart = FOG_START.get();
            vanillaOverlap = VANILLA_OVERLAP.get();
            readSavedChunks = READ_SAVED_CHUNKS.get();
            generateFromSeed = GENERATE_FROM_SEED.get();
            diskCache = DISK_CACHE.get();
            samplesPerPass = SAMPLES_PER_PASS.get();
            uploadRows = UPLOAD_ROWS.get();
            shaderCompat = SHADER_COMPAT.get();
            entityCulling = ENTITY_CULLING.get();
            entityCullRange = ENTITY_CULL_RANGE.get();
            entityCullInterval = ENTITY_CULL_INTERVAL.get();
            fillGaps = FILL_GAPS.get();
            blockyLevels = BLOCKY_LEVELS.get();
            shaderDepthCompress = DEPTH_COMPRESS.get();
            shaderMode = SHADER_MODE.get();
            scanBudgetMs = SCAN_BUDGET_MS.get();
            saveReadsPerSec = SAVE_READS_PER_SEC.get();
            lodThreads = LOD_THREADS.get();
            cpuPercent = CPU_PERCENT.get();
            adaptiveLoad = ADAPTIVE_LOAD.get();
            disableFog = DISABLE_FOG.get();
        } catch (IllegalStateException notLoadedYet) {
            // keep defaults
        }
    }

    /** Grid resolution rounded to a multiple of 32 in [128, 512]. */
    public static int gridRes() {
        int r = Math.round(gridSize / 32f) * 32;
        return Math.max(128, Math.min(512, r));
    }

    /** Radius (blocks) of the sharpest band, limited so the clipmap window keeps a loading margin around it. */
    public static int lodBase(int res) {
        return Math.max(16, Math.min(lodBaseRadius, res / 2 - 32));
    }

    /**
     * Number of LOD levels. Level i has cells of (1 << i) blocks and is drawn up to lodBase << i blocks from the
     * camera (128 / 256 / 512 / 1024 ...), so we need enough levels to reach the far distance.
     */
    public static int levelCount(int res) {
        long need = farDistance * 16L;
        long base = lodBase(res);
        int l = 1;
        while (l < 8 && (base << (l - 1)) < need) l++;
        return l;
    }

    /** Outer edge (chebyshev distance in blocks) up to which level li is drawn. The last level reaches the far distance. */
    public static float lodOuter(int li, int count, int res) {
        return li >= count - 1 ? 1.0e9f : (float) ((long) lodBase(res) << li);
    }
}
