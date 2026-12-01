package com.smartwardrobe.local;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** In-memory laundry policy. No Android APIs, persistence, or UI dependencies. */
final class LaundryGrouping {
    static final float DARK_VALUE = .35f;
    static final float VIVID_SATURATION = .35f;

    enum Kind { MACHINE, HAND, DRY_CLEAN, SPECIAL, UNLABELLED }
    enum ColorTier { DARK, VIVID, LIGHT, UNKNOWN }
    enum Gentleness { NORMAL, GENTLE, VERY_GENTLE }
    enum Risk { FLAT_DRY, NO_TUMBLE, NO_BLEACH }

    /** HSV components in [0, 1], supplied by ImageAnalysis. */
    record Color(float saturation, float value) {}
    record Item<T>(T value, boolean dirty, boolean archived, String symbols, List<Color> colors) {}
    record RiskCount(Risk risk, int count) {}
    record Restrictions(int flatDry, int noTumble, int noBleach) {
        List<RiskCount> badges() {
            List<RiskCount> result = new ArrayList<>();
            if (flatDry > 0) result.add(new RiskCount(Risk.FLAT_DRY, flatDry));
            if (noTumble > 0) result.add(new RiskCount(Risk.NO_TUMBLE, noTumble));
            if (noBleach > 0) result.add(new RiskCount(Risk.NO_BLEACH, noBleach));
            return result;
        }
    }
    record Group<T>(Kind kind, ColorTier color, List<T> items, int maxTemperature,
                    Gentleness gentleness, Restrictions restrictions) {
        boolean canBatch() {
            return items.size() > 1 && (kind == Kind.MACHINE || kind == Kind.HAND || kind == Kind.DRY_CLEAN);
        }
        boolean hasCareNotes() { return !restrictions.badges().isEmpty(); }
    }

    private record Key(Kind kind, ColorTier color) {}
    private static final Set<String> WASH = symbols(CareSymbols.GROUPS[0]);
    private static final Set<String> DRY_CLEAN = symbols("专业干洗 · P", "专业干洗 · P 柔和",
            "专业干洗 · F", "专业干洗 · F 柔和", "专业干洗 · A");
    private static final Set<String> FLAT = symbols("平铺晾干", "滴水平铺晾干",
            "阴凉处平铺晾干", "阴凉处滴水平铺晾干");

    private LaundryGrouping() {}

    private static Set<String> symbols(String... values) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(values)));
    }

    private static Set<String> readSymbols(String value) {
        return Arrays.stream((value == null ? "" : value).split("\\R"))
                .map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
    }

    static List<Risk> itemRisks(String symbols, Group<?> group) {
        return itemRisks(readSymbols(symbols), group.kind(), group.color());
    }

    private static List<Risk> itemRisks(Set<String> symbols, Kind kind, ColorTier color) {
        List<Risk> result = new ArrayList<>();
        if (symbols.stream().anyMatch(FLAT::contains)) result.add(Risk.FLAT_DRY);
        if (symbols.contains("不可滚筒烘干")) result.add(Risk.NO_TUMBLE);
        boolean lightWash = color == ColorTier.LIGHT && (kind == Kind.MACHINE || kind == Kind.HAND);
        if (lightWash && (symbols.contains("不可漂白") || symbols.contains("仅氧漂"))) result.add(Risk.NO_BLEACH);
        return result;
    }

    static ColorTier colorTier(List<Color> colors) {
        if (colors == null || colors.isEmpty()) return ColorTier.UNKNOWN;
        boolean vivid = false;
        for (Color color : colors) {
            // A later dark accent must override an earlier vivid or light swatch.
            if (color.value() < DARK_VALUE) return ColorTier.DARK;
            if (color.saturation() >= VIVID_SATURATION) vivid = true;
        }
        return vivid ? ColorTier.VIVID : ColorTier.LIGHT;
    }

    static <T> List<Group<T>> group(List<Item<T>> items) {
        Map<Key, Accumulator<T>> buckets = new LinkedHashMap<>();
        for (Item<T> item : items) {
            if (!item.dirty() || item.archived()) continue;
            Set<String> symbols = readSymbols(item.symbols());
            Kind kind = kind(symbols);
            boolean water = kind == Kind.MACHINE || kind == Kind.HAND;
            Key key = new Key(kind, water ? colorTier(item.colors()) : null);
            buckets.computeIfAbsent(key, k -> new Accumulator<>()).add(item.value(), symbols, key);
        }
        List<Group<T>> result = new ArrayList<>();
        buckets.forEach((key, value) -> result.add(value.finish(key)));
        // Keep existing priority: batch-capable groups first, then largest group; ties stay stable.
        result.sort((a, b) -> {
            int batch = Boolean.compare(b.canBatch(), a.canBatch());
            return batch == 0 ? Integer.compare(b.items().size(), a.items().size()) : batch;
        });
        return result;
    }

    private static Kind kind(Set<String> symbols) {
        boolean dryClean = !symbols.contains("不可干洗") && symbols.stream().anyMatch(DRY_CLEAN::contains);
        if (symbols.contains("不可水洗")) return dryClean ? Kind.DRY_CLEAN : Kind.SPECIAL;
        if (symbols.contains("手洗")) return Kind.HAND;
        if (symbols.stream().anyMatch(WASH::contains)) return Kind.MACHINE;
        if (dryClean) return Kind.DRY_CLEAN;
        if (symbols.contains("不可干洗")) return Kind.SPECIAL;
        // Professional wet-cleaning alone supplies neither a water-wash nor a dry-clean label.
        return Kind.UNLABELLED;
    }

    private static final class Accumulator<T> {
        final List<T> items = new ArrayList<>();
        int temperature, gentleness, noTumble, flatDry, noBleach;

        void add(T item, Set<String> symbols, Key key) {
            items.add(item);
            boolean water = key.kind() == Kind.MACHINE || key.kind() == Kind.HAND;
            if (water) for (String symbol : symbols) {
                if (!WASH.contains(symbol) || !symbol.startsWith("最高 ")) continue;
                int value = Integer.parseInt(symbol.substring(3, symbol.indexOf('°')));
                temperature = temperature == 0 ? value : Math.min(temperature, value);
                int level = symbol.endsWith("极柔洗") ? 2 : symbol.endsWith("柔洗") ? 1 : 0;
                gentleness = Math.max(gentleness, level);
            }
            // The same per-item policy drives both levels, counting each garment only once per risk.
            for (Risk risk : itemRisks(symbols, key.kind(), key.color())) switch (risk) {
                case FLAT_DRY -> flatDry++;
                case NO_TUMBLE -> noTumble++;
                case NO_BLEACH -> noBleach++;
            }
        }

        Group<T> finish(Key key) {
            return new Group<>(key.kind(), key.color(), Collections.unmodifiableList(new ArrayList<>(items)), temperature,
                    Gentleness.values()[gentleness], new Restrictions(flatDry, noTumble, noBleach));
        }
    }
}
