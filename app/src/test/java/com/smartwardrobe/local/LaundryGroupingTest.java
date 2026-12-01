package com.smartwardrobe.local;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;
import static com.smartwardrobe.local.LaundryGrouping.*;

public class LaundryGroupingTest {
    private static final Color WHITE = new Color(0, 1);
    private static final Color RED = new Color(1, 1);
    private static final Color BLACK = new Color(0, 0);

    private Item<String> item(String name, String symbols, Color... colors) {
        return new Item<>(name, true, false, symbols, List.of(colors));
    }

    @Test public void machineBatchesUseLowestTemperatureAndGentlestCycle() {
        var groups = group(List.of(item("a", "最高 40°C", WHITE),
                item("b", "最高 30°C · 柔洗", WHITE), item("c", "最高 60°C", WHITE)));
        assertEquals(1, groups.size());
        var batch = groups.get(0);
        assertEquals(30, batch.maxTemperature());
        assertEquals(Gentleness.GENTLE, batch.gentleness());
        assertTrue(batch.canBatch());
        assertEquals("浅色机洗", UiLanguage.laundryTitle(batch, false));
        assertEquals("Light wash", UiLanguage.laundryTitle(batch, true));
        assertEquals(List.of("≤30°C", "轻柔"), UiLanguage.laundryParameters(batch, false));
        assertEquals(List.of("≤30°C", "Gentle"), UiLanguage.laundryParameters(batch, true));
    }

    @Test public void veryGentleWinsRegardlessOfTemperatureOrInputOrder() {
        var batch = group(List.of(item("a", "最高 40°C · 极柔洗", WHITE),
                item("b", "最高 20°C", WHITE), item("c", "最高 30°C · 柔洗", WHITE))).get(0);
        assertEquals(20, batch.maxTemperature());
        assertEquals(Gentleness.VERY_GENTLE, batch.gentleness());
    }

    @Test public void everyExistingTemperatureSymbolIsMapped() {
        for (String symbol : CareSymbols.GROUPS[0]) {
            if (!symbol.startsWith("最高 ")) continue;
            var batch = group(List.of(item("a", symbol, WHITE))).get(0);
            assertEquals(Kind.MACHINE, batch.kind());
            assertEquals(Integer.parseInt(symbol.substring(3, symbol.indexOf('°'))), batch.maxTemperature());
            assertEquals(symbol.endsWith("极柔洗") ? Gentleness.VERY_GENTLE
                    : symbol.endsWith("柔洗") ? Gentleness.GENTLE : Gentleness.NORMAL, batch.gentleness());
        }
    }

    @Test public void handAndMachineStaySeparateAndHandKeepsTemperatureOnly() {
        var groups = group(List.of(item("machine", "最高 30°C", WHITE),
                item("hand1", "手洗\n最高 40°C · 极柔洗", WHITE),
                item("hand2", "手洗\n最高 30°C", WHITE)));
        assertEquals(2, groups.size());
        var hand = groups.get(0);
        assertEquals(Kind.HAND, hand.kind());
        assertEquals(List.of("hand1", "hand2"), hand.items());
        assertEquals("浅色手洗", UiLanguage.laundryTitle(hand, false));
        assertEquals(List.of("≤30°C"), UiLanguage.laundryParameters(hand, false));
        assertTrue(hand.canBatch());
        assertEquals(Kind.MACHINE, groups.get(1).kind());
        assertFalse(groups.get(1).canBatch());
    }

    @Test public void unspecifiedTemperatureIsOmittedAndDoesNotOverrideMarkedLimit() {
        var hand = group(List.of(item("a", "手洗", WHITE))).get(0);
        assertEquals(0, hand.maxTemperature());
        assertTrue(UiLanguage.laundryParameters(hand, false).isEmpty());
        assertEquals(40, group(List.of(item("a", "手洗", WHITE),
                item("b", "手洗\n最高 40°C", WHITE))).get(0).maxTemperature());
        assertEquals(List.of("常规"),
                UiLanguage.laundryParameters(group(List.of(item("a", "洗涤", WHITE))).get(0), false));
    }

    @Test public void allSwatchesDetermineOneRiskTier() {
        assertEquals(ColorTier.VIVID, colorTier(List.of(WHITE, RED)));
        assertEquals(ColorTier.DARK, colorTier(List.of(WHITE, BLACK)));
        assertEquals(ColorTier.DARK, colorTier(List.of(RED, WHITE, BLACK)));
        assertEquals(ColorTier.LIGHT, colorTier(List.of(WHITE, new Color(.2f, .9f))));
        assertEquals(ColorTier.UNKNOWN, colorTier(List.of()));
    }

    @Test public void exactThresholdsHaveNoGapOrOverlap() {
        assertEquals(ColorTier.DARK, colorTier(List.of(new Color(1, Math.nextDown(.35f)))));
        assertEquals(ColorTier.VIVID, colorTier(List.of(new Color(.35f, .35f))));
        assertEquals(ColorTier.LIGHT, colorTier(List.of(new Color(Math.nextDown(.35f), .35f))));
        assertEquals(ColorTier.LIGHT, colorTier(List.of(new Color(0, .35f))));
    }

    @Test public void colorLayersSplitWaterBatchesIncludingUnrecordedColors() {
        var groups = group(List.of(item("vivid", "最高 30°C", WHITE, RED),
                item("dark", "最高 30°C", WHITE, BLACK), item("light", "最高 30°C", WHITE),
                item("unknown", "最高 30°C")));
        assertEquals(4, groups.size());
        assertEquals(List.of(ColorTier.VIVID, ColorTier.DARK, ColorTier.LIGHT, ColorTier.UNKNOWN),
                groups.stream().map(Group::color).toList());
    }

    @Test public void nonWashableItemsSplitByEveryAllowedDryCleaningSymbolWithoutColorLayers() {
        List<Item<String>> inputs = new ArrayList<>();
        for (String symbol : List.of("专业干洗 · P", "专业干洗 · P 柔和", "专业干洗 · F",
                "专业干洗 · F 柔和", "专业干洗 · A")) {
            inputs.add(item(symbol, "不可水洗\n" + symbol, symbol.endsWith("A") ? BLACK : WHITE));
        }
        var batch = group(inputs).get(0);
        assertEquals(Kind.DRY_CLEAN, batch.kind());
        assertNull(batch.color());
        assertEquals(5, batch.items().size());
        assertTrue(batch.canBatch());
        assertEquals("可送干洗", UiLanguage.laundryTitle(batch, false));
    }

    @Test public void prohibitionsOverridePermissionAndWetCleaningIsNotDryCleaning() {
        var special = group(List.of(item("conflict", "不可水洗\n专业干洗 · P\n不可干洗", WHITE),
                item("wet", "不可水洗\n专业湿洗 · W", BLACK), item("none", "不可水洗"),
                item("waterConflict", "最高 30°C\n手洗\n不可水洗"))).get(0);
        assertEquals(Kind.SPECIAL, special.kind());
        assertEquals(4, special.items().size());
        assertFalse(special.canBatch());
        assertNull(special.color());
    }

    @Test public void professionalOnlyAndMissingLabelsAreHandledConservatively() {
        var groups = group(List.of(item("dry1", "专业干洗 · P", WHITE),
                item("dry2", "专业干洗 · A", BLACK), item("wet", "专业湿洗 · W"),
                item("noDry", "不可干洗"), item("missing1", ""),
                item("missing2", "不可漂白\n不可熨烫")));
        assertEquals(3, groups.size());
        assertEquals(Kind.DRY_CLEAN, groups.get(0).kind());
        for (var batch : groups) if (batch.kind() != Kind.DRY_CLEAN) assertFalse(batch.canBatch());
        assertEquals(List.of("wet", "missing1", "missing2"),
                groups.stream().filter(g -> g.kind() == Kind.UNLABELLED).findFirst().orElseThrow().items());
    }

    @Test public void onlyDirtyNonArchivedItemsParticipateAndStoredItemsRemainEligible() {
        var groups = group(List.of(item("dirty", "最高 30°C", WHITE),
                new Item<>("clean", false, false, "最高 30°C", List.of(WHITE)),
                new Item<>("archived", true, true, "最高 30°C", List.of(WHITE))));
        assertEquals(List.of("dirty"), groups.get(0).items());
        assertFalse(groups.get(0).canBatch());
    }

    @Test public void restrictionsCountItemsAndNeverSplitBatches() {
        var batch = group(List.of(item("a", "最高 30°C\n不可滚筒烘干\n不可滚筒烘干\n平铺晾干\n不可漂白", WHITE),
                item("b", "最高 40°C\n不可滚筒烘干\n阴凉处滴水平铺晾干\n仅氧漂", WHITE),
                item("c", "最高 30°C\n可漂白", WHITE))).get(0);
        var r = batch.restrictions();
        assertEquals(3, batch.items().size());
        assertEquals(2, r.noTumble());
        assertEquals(2, r.flatDry());
        assertEquals(2, r.noBleach());
        assertEquals(List.of("平铺 2", "禁烘 2", "禁漂 2"), UiLanguage.laundryHints(r, false));
        assertEquals(List.of("Dry flat 2", "No dry 2", "No bleach 2"), UiLanguage.laundryHints(r, true));
        assertEquals(List.of("平铺", "禁烘", "禁漂"), UiLanguage.laundryItemHints(
                "不可滚筒烘干\n平铺晾干\n不可漂白", batch, false));
    }

    @Test public void onlyFlatDryAndNoTumbleSurviveAllExistingDryingSymbols() {
        for (String symbol : CareSymbols.GROUPS[2]) {
            var batch = group(List.of(item("a", "手洗\n" + symbol))).get(0);
            boolean strong = List.of("不可滚筒烘干", "平铺晾干", "滴水平铺晾干",
                    "阴凉处平铺晾干", "阴凉处滴水平铺晾干").contains(symbol);
            assertEquals(symbol, strong, !batch.restrictions().badges().isEmpty());
            assertEquals(symbol, strong, !UiLanguage.laundryItemHints(symbol, batch, false).isEmpty());
        }
    }

    @Test public void emptyHintsAreEmptyInBothLanguagesForGoneVisibility() {
        var r = group(List.of(item("a", "最高 30°C\n可漂白\n高温滚筒烘干", WHITE))).get(0).restrictions();
        assertTrue(r.badges().isEmpty());
        assertTrue(UiLanguage.laundryHints(r, false).isEmpty());
        assertTrue(UiLanguage.laundryHints(r, true).isEmpty());
    }

    @Test public void batchPriorityStaysAboveLargerSpecialGroupAndTiesAreStable() {
        var groups = group(List.of(item("s1", "不可水洗"), item("s2", "不可水洗"), item("s3", "不可水洗"),
                item("h1", "手洗", WHITE), item("h2", "手洗", WHITE),
                item("m1", "最高 30°C", WHITE), item("m2", "最高 30°C", WHITE)));
        assertEquals(List.of(Kind.HAND, Kind.MACHINE, Kind.SPECIAL), groups.stream().map(Group::kind).toList());
    }

    @Test public void dynamicEnglishCopyHasNoChineseForAnyKindColorOrRestriction() {
        List<Item<String>> inputs = new ArrayList<>();
        for (String[] family : CareSymbols.GROUPS) for (int i = 1; i < family.length; i++)
            inputs.add(item(family[i], family[i], WHITE));
        for (Color color : List.of(WHITE, RED, BLACK)) inputs.add(item("color", "手洗", color));
        inputs.add(item("noColor", "手洗"));
        for (var batch : group(inputs)) {
            String copy = UiLanguage.laundryTitle(batch, true) + UiLanguage.laundryParameters(batch, true)
                    + UiLanguage.laundryHints(batch.restrictions(), true);
            assertFalse(copy, copy.matches("(?s).*[\\u3400-\\u9fff].*"));
            String title = UiLanguage.laundryTitle(batch, false);
            assertTrue(title, title.length() >= 2 && title.length() <= 6);
            assertFalse(title, title.matches(".*[·/|（）()].*"));
        }
    }

    @Test public void bleachingIsOnlyReportedForLightWaterWashGroups() {
        for (String wash : List.of("手洗", "最高 30°C")) {
            for (Color color : List.of(WHITE, RED, BLACK)) {
                String symbols = wash + "\n不可漂白\n仅氧漂\n不可漂白";
                var batch = group(List.of(item("a", symbols, color), item("b", symbols, color))).get(0);
                assertEquals(color == WHITE ? 2 : 0, batch.restrictions().noBleach());
                assertEquals(color == WHITE ? List.of("禁漂") : List.of(),
                        UiLanguage.laundryItemHints(symbols, batch, false));
            }
            var unknown = group(List.of(item("a", wash + "\n仅氧漂"))).get(0);
            assertEquals(0, unknown.restrictions().noBleach());
        }
        for (String wash : List.of("不可水洗\n专业干洗 · P", "不可水洗", "")) {
            var batch = group(List.of(item("a", wash + "\n不可漂白", WHITE))).get(0);
            assertEquals(0, batch.restrictions().noBleach());
        }
    }

    @Test public void regularDryingAndIroningAreSilentAtBothLevels() {
        String symbols = "手洗\n悬挂晾干\n阴凉处悬挂晾干\n滴水悬挂晾干\n常温滚筒烘干\n"
                + "低温滚筒烘干\n中温滚筒烘干\n高温滚筒烘干\n不可熨烫";
        var batch = group(List.of(item("a", symbols, WHITE))).get(0);
        assertTrue(batch.restrictions().badges().isEmpty());
        assertTrue(LaundryGrouping.itemRisks(symbols, batch).isEmpty());
        assertTrue(UiLanguage.laundryItemHints(symbols, batch, true).isEmpty());
    }

    @Test public void anItemsRisksDoNotInheritItsNeighborsRestrictions() {
        var batch = group(List.of(item("a", "最高 30°C\n不可滚筒烘干", WHITE),
                item("b", "最高 40°C\n平铺晾干", WHITE))).get(0);
        assertEquals(List.of("禁烘"), UiLanguage.laundryItemHints("不可滚筒烘干", batch, false));
        assertEquals(List.of("平铺"), UiLanguage.laundryItemHints("平铺晾干", batch, false));
        assertTrue(UiLanguage.laundryItemHints("", batch, false).isEmpty());
    }

    @Test public void strongRisksGateBatchConfirmationWhileRegularLabelsDoNot() {
        assertTrue(group(List.of(item("a", "手洗\n不可滚筒烘干", WHITE))).get(0).hasCareNotes());
        assertTrue(group(List.of(item("a", "手洗\n平铺晾干", BLACK))).get(0).hasCareNotes());
        assertTrue(group(List.of(item("a", "手洗\n仅氧漂", WHITE))).get(0).hasCareNotes());
        assertFalse(group(List.of(item("a", "手洗\n仅氧漂", RED))).get(0).hasCareNotes());
        assertFalse(group(List.of(item("a", "手洗\n悬挂晾干\n低温滚筒烘干", WHITE))).get(0).hasCareNotes());
    }

    @Test public void unknownColorsUseShortStandardHeadingsAndParameterFreeGroupsStayEmpty() {
        var machine = group(List.of(item("a", "最高 30°C"))).get(0);
        var hand = group(List.of(item("a", "手洗"))).get(0);
        assertEquals("常规机洗", UiLanguage.laundryTitle(machine, false));
        assertEquals("Standard wash", UiLanguage.laundryTitle(machine, true));
        assertEquals("常规手洗", UiLanguage.laundryTitle(hand, false));
        assertEquals("Hand wash", UiLanguage.laundryTitle(hand, true));
        var dry = group(List.of(item("a", "不可水洗\n专业干洗 · P"))).get(0);
        assertEquals("Dry clean", UiLanguage.laundryTitle(dry, true));
        assertTrue(UiLanguage.laundryParameters(dry, true).isEmpty());
    }

    @Test public void popupDistinguishesNoBleachFromNonChlorineOnly() {
        assertEquals("Do not bleach", UiLanguage.laundryBleachNote("不可漂白\n仅氧漂", true));
        assertEquals("禁用氯漂，仅氧漂", UiLanguage.laundryBleachNote("仅氧漂", false));
        assertEquals("Non-chlorine bleach only", UiLanguage.laundryBleachNote("仅氧漂", true));
        assertEquals("", UiLanguage.laundryBleachNote("可漂白", false));
    }
}
