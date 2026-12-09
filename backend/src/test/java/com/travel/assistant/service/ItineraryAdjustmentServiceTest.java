package com.travel.assistant.service;

import com.travel.itinerary.dto.ItineraryDayVO;
import com.travel.itinerary.dto.ItineraryDetailVO;
import com.travel.itinerary.dto.ItineraryItemVO;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ItineraryAdjustmentServiceTest {

    @Test
    void parsesRelaxDayWithChineseNumber() {
        ItineraryAdjustmentService.Command command = ItineraryAdjustmentService.parse("第三天太赶了，少安排一个");
        assertEquals(ItineraryAdjustmentService.Action.RELAX_DAY, command.action());
        assertEquals(3, command.dayIndex());
    }

    @Test
    void parsesCheapLodgingAsReplan() {
        ItineraryAdjustmentService.Command command = ItineraryAdjustmentService.parse("酒店换便宜点");
        assertEquals(ItineraryAdjustmentService.Action.REPLAN, command.action());
    }

    @Test
    void parsesLockAndUnlock() {
        ItineraryAdjustmentService.Command lock = ItineraryAdjustmentService.parse("锁定条目 123");
        assertEquals(ItineraryAdjustmentService.Action.LOCK, lock.action());
        assertEquals(123L, lock.itemId());
        assertTrue(lock.locked());
        ItineraryAdjustmentService.Command unlock = ItineraryAdjustmentService.parse("取消必去 123");
        assertEquals(false, unlock.locked());
    }

    @Test
    void parsesReplacementIdsWithoutCallingModel() {
        ItineraryAdjustmentService.Command command = ItineraryAdjustmentService.parse("把 123 换成 456");
        assertEquals(ItineraryAdjustmentService.Action.REPLACE, command.action());
        assertEquals(123L, command.itemId());
        assertEquals(456L, command.poiId());
    }

    @Test
    void parsesRemovePointsWithExplicitCount() {
        ItineraryAdjustmentService.Command command = ItineraryAdjustmentService.parse("第二天删掉两个点位");
        assertEquals(ItineraryAdjustmentService.Action.REMOVE_POINTS, command.action());
        assertEquals(2, command.dayIndex());
        assertEquals(2, command.count());

        ItineraryAdjustmentService.Command verbFirst = ItineraryAdjustmentService.parse("删掉第2天1个点");
        assertEquals(ItineraryAdjustmentService.Action.REMOVE_POINTS, verbFirst.action());
        assertEquals(2, verbFirst.dayIndex());
        assertEquals(1, verbFirst.count());
    }

    @Test
    void removePointsDefaultsToOneWhenCountMissing() {
        ItineraryAdjustmentService.Command command = ItineraryAdjustmentService.parse("第二天去掉点位");
        assertEquals(ItineraryAdjustmentService.Action.REMOVE_POINTS, command.action());
        assertEquals(1, command.count());
    }

    @Test
    void relaxStillWinsWhenOnlyTiredWords() {
        ItineraryAdjustmentService.Command command = ItineraryAdjustmentService.parse("第二天太赶了");
        assertEquals(ItineraryAdjustmentService.Action.RELAX_DAY, command.action());
    }

    @Test
    void rejectsUnsupportedOrAmbiguousInstruction() {
        assertNull(ItineraryAdjustmentService.parse("帮我安排一下"));
        assertNull(ItineraryAdjustmentService.parse("太赶了"));
    }

    @Test
    void parsesLocateByNameOrDay() {
        ItineraryAdjustmentService.Command byName = ItineraryAdjustmentService.parse("西湖在哪天");
        assertEquals(ItineraryAdjustmentService.Action.LOCATE, byName.action());
        assertEquals("西湖", byName.targetName());

        ItineraryAdjustmentService.Command byDay = ItineraryAdjustmentService.parse("第2天有哪些点");
        assertEquals(ItineraryAdjustmentService.Action.LOCATE, byDay.action());
        assertEquals(2, byDay.dayIndex());
        assertTrue(byDay.targetName() == null || byDay.targetName().isBlank());
    }

    @Test
    void parsesDeleteByName() {
        ItineraryAdjustmentService.Command byDay = ItineraryAdjustmentService.parse("删掉第二天的西湖");
        assertEquals(ItineraryAdjustmentService.Action.DELETE, byDay.action());
        assertEquals(2, byDay.dayIndex());
        assertEquals("西湖", byDay.targetName());

        ItineraryAdjustmentService.Command ba = ItineraryAdjustmentService.parse("把灵隐寺删了");
        assertEquals(ItineraryAdjustmentService.Action.DELETE, ba.action());
        assertEquals("灵隐寺", ba.targetName());

        ItineraryAdjustmentService.Command subject = ItineraryAdjustmentService.parse("西湖不要了");
        assertEquals(ItineraryAdjustmentService.Action.DELETE, subject.action());
        assertEquals("西湖", subject.targetName());
    }

    @Test
    void countBasedRemoveStillWinsOverDeleteByName() {
        ItineraryAdjustmentService.Command command = ItineraryAdjustmentService.parse("第二天删掉两个点位");
        assertEquals(ItineraryAdjustmentService.Action.REMOVE_POINTS, command.action());
    }

    @Test
    void parsesLockByName() {
        ItineraryAdjustmentService.Command lock = ItineraryAdjustmentService.parse("西湖必去");
        assertEquals(ItineraryAdjustmentService.Action.LOCK_NAME, lock.action());
        assertTrue(lock.locked());
        assertEquals("西湖", lock.targetName());

        ItineraryAdjustmentService.Command withDay =
                ItineraryAdjustmentService.parse("把第二天的灵隐寺设为必去");
        assertEquals(ItineraryAdjustmentService.Action.LOCK_NAME, withDay.action());
        assertEquals(2, withDay.dayIndex());
        assertEquals("灵隐寺", withDay.targetName());

        ItineraryAdjustmentService.Command unlock =
                ItineraryAdjustmentService.parse("取消西湖必去");
        assertEquals(ItineraryAdjustmentService.Action.LOCK_NAME, unlock.action());
        assertFalse(unlock.locked());
        assertEquals("西湖", unlock.targetName());

        ItineraryAdjustmentService.Command idLock = ItineraryAdjustmentService.parse("锁定123");
        assertEquals(ItineraryAdjustmentService.Action.LOCK, idLock.action());

        ItineraryAdjustmentService.Command delete =
                ItineraryAdjustmentService.parse("西湖不用去了");
        assertEquals(ItineraryAdjustmentService.Action.DELETE, delete.action());
    }

    @Test
    void parsesAddByName() {
        ItineraryAdjustmentService.Command direct = ItineraryAdjustmentService.parse("第二天加个西湖");
        assertEquals(ItineraryAdjustmentService.Action.ADD, direct.action());
        assertEquals(2, direct.dayIndex());
        assertEquals("西湖", direct.replacementName());
        assertNull(direct.targetName());

        ItineraryAdjustmentService.Command after =
                ItineraryAdjustmentService.parse("在灵隐寺后面加楼外楼");
        assertEquals(ItineraryAdjustmentService.Action.ADD, after.action());
        assertEquals("灵隐寺", after.targetName());
        assertEquals("楼外楼", after.replacementName());

        ItineraryAdjustmentService.Command afterWithDay =
                ItineraryAdjustmentService.parse("第三天在灵隐寺后面加楼外楼");
        assertEquals(3, afterWithDay.dayIndex());
        assertEquals("灵隐寺", afterWithDay.targetName());

        ItineraryAdjustmentService.Command addDay = ItineraryAdjustmentService.parse("加一天");
        assertEquals(ItineraryAdjustmentService.Action.ADD_DAY_ACTION, addDay.action());
        assertNull(ItineraryAdjustmentService.parse("帮我安排一下"));    }

    @Test
    void parsesStayTravelAndLodgingTime() {
        ItineraryAdjustmentService.Command stay = ItineraryAdjustmentService.parse("西湖玩90分钟");
        assertEquals(ItineraryAdjustmentService.Action.STAY, stay.action());
        assertEquals("西湖", stay.targetName());
        assertEquals(90, stay.count());

        ItineraryAdjustmentService.Command stayHour =
                ItineraryAdjustmentService.parse("把西湖改成停留1.5小时");
        assertEquals(ItineraryAdjustmentService.Action.STAY, stayHour.action());
        assertEquals(90, stayHour.count());

        ItineraryAdjustmentService.Command travelDay = ItineraryAdjustmentService.parse("第二天打车");
        assertEquals(ItineraryAdjustmentService.Action.TRAVEL_DAY, travelDay.action());
        assertEquals(2, travelDay.dayIndex());
        assertEquals("driving", travelDay.replacementName());

        ItineraryAdjustmentService.Command travelItem =
                ItineraryAdjustmentService.parse("把到西湖这段改成骑行");
        assertEquals(ItineraryAdjustmentService.Action.TRAVEL, travelItem.action());
        assertEquals("西湖", travelItem.targetName());
        assertEquals("cycling", travelItem.replacementName());

        ItineraryAdjustmentService.Command lodging = ItineraryAdjustmentService.parse("酒店18点入住");
        assertEquals(ItineraryAdjustmentService.Action.LODGING_TIME, lodging.action());
        assertEquals("18:00", lodging.replacementName());

        ItineraryAdjustmentService.Command lodgingMinute =
                ItineraryAdjustmentService.parse("把住宿入住时间改成18:30");
        assertEquals("18:30", lodgingMinute.replacementName());

        ItineraryAdjustmentService.Command lodgingCn =
                ItineraryAdjustmentService.parse("第二天住宿18：30入住");
        assertEquals(2, lodgingCn.dayIndex());
        assertEquals("18:30", lodgingCn.replacementName());
    }

    @Test
    void parsesPositionReferences() {
        ItineraryAdjustmentService.Command delete =
                ItineraryAdjustmentService.parse("删掉第1天的第二个");
        assertEquals(ItineraryAdjustmentService.Action.DELETE, delete.action());
        assertEquals(1, delete.dayIndex());
        assertEquals("第二个", delete.targetName());

        ItineraryAdjustmentService.Command lastLock =
                ItineraryAdjustmentService.parse("第2天的最后一个必去");
        assertEquals(ItineraryAdjustmentService.Action.LOCK_NAME, lastLock.action());
        assertEquals(2, lastLock.dayIndex());
        assertEquals("最后一个", lastLock.targetName());

        ItineraryAdjustmentService.Command replace =
                ItineraryAdjustmentService.parse("把第二个换成灵隐寺");
        assertEquals(ItineraryAdjustmentService.Action.REPLACE_NAME, replace.action());
        assertEquals("第二个", replace.targetName());

        ItineraryAdjustmentService.Command move = ItineraryAdjustmentService.parse("把第二个挪到第二天");
        assertEquals(ItineraryAdjustmentService.Action.MOVE_ITEM, move.action());
        assertEquals("第二个", move.targetName());
        assertEquals(2, move.count());
    }

    @Test
    void resolvesPositionWithinDayIgnoringLodging() {
        ItineraryItemResolver resolver = new ItineraryItemResolver();
        ItineraryDetailVO detail = new ItineraryDetailVO();
        detail.setDays(new ArrayList<>());
        ItineraryDayVO day = new ItineraryDayVO();
        day.setDayIndex(1);
        day.setItems(new ArrayList<>());
        day.getItems().add(item(11L, "第一站", "visit"));
        day.getItems().add(item(12L, "酒店", "lodging"));
        day.getItems().add(item(13L, "第二站", "visit"));
        detail.getDays().add(day);

        assertEquals(13L, resolver.findByPosition(detail, 1, 2).get(0).itemId());
        assertEquals(13L, resolver.findByPosition(detail, 1, -1).get(0).itemId());
        assertTrue(resolver.findByPosition(detail, 1, 3).isEmpty());
        assertEquals(13L, resolver.findByPosition(detail, null, -1).get(0).itemId());
    }

    private static ItineraryItemVO item(Long id, String name, String type) {
        ItineraryItemVO item = new ItineraryItemVO();
        item.setId(id);
        item.setPoiId(id);
        item.setPoiName(name);
        item.setItemType(type);
        return item;
    }

    @Test
    void parsesStructureActions() {
        ItineraryAdjustmentService.Command add = ItineraryAdjustmentService.parse("再加一天");
        assertEquals(ItineraryAdjustmentService.Action.ADD_DAY_ACTION, add.action());
        assertEquals(1, add.count());

        ItineraryAdjustmentService.Command remove = ItineraryAdjustmentService.parse("删掉第三天");
        assertEquals(ItineraryAdjustmentService.Action.REMOVE_DAY_ACTION, remove.action());
        assertEquals(3, remove.dayIndex());

        ItineraryAdjustmentService.Command last = ItineraryAdjustmentService.parse("最后一天不要了");
        assertEquals(ItineraryAdjustmentService.Action.REMOVE_DAY_ACTION, last.action());
        assertEquals(-1, last.dayIndex());

        ItineraryAdjustmentService.Command move = ItineraryAdjustmentService.parse("把西湖挪到第二天");
        assertEquals(ItineraryAdjustmentService.Action.MOVE_ITEM, move.action());
        assertEquals("西湖", move.targetName());
        assertEquals(2, move.count());

        ItineraryAdjustmentService.Command moveNoBa =
                ItineraryAdjustmentService.parse("西湖挪到第二天");
        assertEquals(ItineraryAdjustmentService.Action.MOVE_ITEM, moveNoBa.action());
        assertEquals("西湖", moveNoBa.targetName());

        ItineraryAdjustmentService.Command moveWithDay =
                ItineraryAdjustmentService.parse("把第1天的西湖移到第2天");
        assertEquals(1, moveWithDay.dayIndex());
        assertEquals(2, moveWithDay.count());

        assertEquals(ItineraryAdjustmentService.Action.REMOVE_POINTS,
                ItineraryAdjustmentService.parse("第二天删掉两个点位").action());
    }

    @Test
    void parsesReplaceByName() {
        ItineraryAdjustmentService.Command command = ItineraryAdjustmentService.parse("把西湖换成灵隐寺");
        assertEquals(ItineraryAdjustmentService.Action.REPLACE_NAME, command.action());
        assertEquals("西湖", command.targetName());
        assertEquals("灵隐寺", command.replacementName());

        ItineraryAdjustmentService.Command withDay =
                ItineraryAdjustmentService.parse("将第二天的灵隐寺替换为西湖");
        assertEquals(ItineraryAdjustmentService.Action.REPLACE_NAME, withDay.action());
        assertEquals(2, withDay.dayIndex());
        assertEquals("灵隐寺", withDay.targetName());
        assertEquals("西湖", withDay.replacementName());

        ItineraryAdjustmentService.Command idReplace = ItineraryAdjustmentService.parse("把123换成456");
        assertEquals(ItineraryAdjustmentService.Action.REPLACE, idReplace.action());
    }

    @Test
    void distinguishesRemoveFromUnlockWording() {
        // 「不用去了」= 从行程移除，「不必去」= 取消必去但保留点位
        ItineraryAdjustmentService.Command remove = ItineraryAdjustmentService.parse("西湖不用去了");
        assertEquals(ItineraryAdjustmentService.Action.DELETE, remove.action());

        ItineraryAdjustmentService.Command unlock = ItineraryAdjustmentService.parse("西湖不必去");
        assertEquals(ItineraryAdjustmentService.Action.LOCK_NAME, unlock.action());
        assertFalse(unlock.locked());
        assertEquals("西湖", unlock.targetName());
    }

    @Test
    void recognizesNextChoicesAndSlicesCandidates() {
        assertTrue(ItineraryAdjustmentService.isNextChoices("换一批"));
        assertTrue(ItineraryAdjustmentService.isNextChoices("更多"));
        assertFalse(ItineraryAdjustmentService.isNextChoices("换一下"));

        List<Integer> all = IntStream.rangeClosed(1, 17).boxed().toList();
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8), ItineraryAdjustmentService.pageSlice(all, 0));
        assertEquals(List.of(9, 10, 11, 12, 13, 14, 15, 16), ItineraryAdjustmentService.pageSlice(all, 1));
        assertEquals(List.of(17), ItineraryAdjustmentService.pageSlice(all, 2));
        assertTrue(ItineraryAdjustmentService.pageSlice(all, 3).isEmpty());
    }

    @Test
    void parsesPositionWithItemType() {
        ItineraryAdjustmentService.Command delete =
                ItineraryAdjustmentService.parse("删掉第2天最后一个景点");
        assertEquals(ItineraryAdjustmentService.Action.DELETE, delete.action());
        assertEquals(2, delete.dayIndex());
        assertEquals("最后一个景点", delete.targetName());

        ItineraryAdjustmentService.Command lock =
                ItineraryAdjustmentService.parse("第2天第三个餐厅必去");
        assertEquals(ItineraryAdjustmentService.Action.LOCK_NAME, lock.action());
        assertEquals(2, lock.dayIndex());
        assertEquals("第三个餐厅", lock.targetName());

        ItineraryAdjustmentService.PositionSpec lastScenic =
                ItineraryAdjustmentService.positionSpecOf("最后一个景点");
        assertEquals(-1, lastScenic.position());
        assertEquals("visit", lastScenic.itemType());

        ItineraryAdjustmentService.PositionSpec thirdMeal =
                ItineraryAdjustmentService.positionSpecOf("第三个餐厅");
        assertEquals(3, thirdMeal.position());
        assertEquals("meal", thirdMeal.itemType());

        ItineraryAdjustmentService.PositionSpec plain =
                ItineraryAdjustmentService.positionSpecOf("第二个");
        assertEquals(2, plain.position());
        assertNull(plain.itemType());
    }

    @Test
    void resolvesPositionFilteredByItemType() {
        ItineraryItemResolver resolver = new ItineraryItemResolver();
        ItineraryDetailVO detail = new ItineraryDetailVO();
        detail.setDays(new ArrayList<>());
        ItineraryDayVO day = new ItineraryDayVO();
        day.setDayIndex(1);
        day.setItems(new ArrayList<>());
        day.getItems().add(item(21L, "第一景点", "visit"));
        day.getItems().add(item(22L, "第一餐厅", "meal"));
        day.getItems().add(item(23L, "第二景点", "visit"));
        day.getItems().add(item(24L, "酒店", "lodging"));
        detail.getDays().add(day);

        assertEquals(23L, resolver.findByPosition(detail, 1, -1, "visit").get(0).itemId());
        assertEquals(22L, resolver.findByPosition(detail, 1, 1, "meal").get(0).itemId());
        assertTrue(resolver.findByPosition(detail, 1, 2, "meal").isEmpty());
        assertEquals(22L, resolver.findByPosition(detail, 1, 2).get(0).itemId());
    }

    @Test
    void parsesBatchRemoveByType() {
        ItineraryAdjustmentService.Command meals = ItineraryAdjustmentService.parse("删掉所有餐饮");
        assertEquals(ItineraryAdjustmentService.Action.REMOVE_TYPE, meals.action());
        assertEquals("meal", meals.targetName());
        assertNull(meals.dayIndex());

        ItineraryAdjustmentService.Command dayMeals =
                ItineraryAdjustmentService.parse("第2天删掉所有餐饮");
        assertEquals(2, dayMeals.dayIndex());

        ItineraryAdjustmentService.Command sights =
                ItineraryAdjustmentService.parse("把所有景点删掉");
        assertEquals(ItineraryAdjustmentService.Action.REMOVE_TYPE, sights.action());
        assertEquals("visit", sights.targetName());
    }

    @Test
    void mergesTrailingDayIntoPreviousSegment() {
        assertEquals(List.of("第2天太赶"), ItineraryAdjustmentService.split("太赶，第2天"));
        assertEquals(List.of("第2天太赶"), ItineraryAdjustmentService.split("第2天，太赶"));
    }

    @Test
    void resolvesMaintainedAliasTable() {
        assertEquals(List.of("河坊街", "清河坊步行街"), PoiAliasTable.keywords("河坊街"));
        assertEquals(List.of("西湖"), PoiAliasTable.keywords("西湖"));
        assertEquals("断桥残雪", PoiAliasTable.canonicalOf("断桥"));
        assertEquals("灵隐寺", PoiAliasTable.canonicalOf("灵隐"));
        assertTrue(PoiAliasTable.aliases().contains("雷峰塔"));
    }

    @Test
    void itemResolverFindsAliasName() {
        ItineraryItemResolver resolver = new ItineraryItemResolver();
        ItineraryDetailVO detail = new ItineraryDetailVO();
        detail.setDays(new ArrayList<>());
        ItineraryDayVO day = new ItineraryDayVO();
        day.setDayIndex(1);
        day.setItems(new ArrayList<>());
        day.getItems().add(item(31L, "清河坊步行街", "visit"));
        detail.getDays().add(day);

        List<ItineraryItemResolver.Match> byAlias = resolver.find(detail, 1, "河坊街");
        assertEquals(1, byAlias.size());
        assertEquals("清河坊步行街", byAlias.get(0).poiName());
        assertEquals(31L, byAlias.get(0).itemId());
        assertTrue(resolver.find(detail, 1, "断桥").isEmpty());
    }

    @Test
    void keepsItemTypeWhenLocatingByPosition() {
        ItineraryAdjustmentService.Command command =
                ItineraryAdjustmentService.parse("第2天最后一个景点在哪");
        assertEquals(ItineraryAdjustmentService.Action.LOCATE, command.action());
        assertEquals(2, command.dayIndex());
        assertEquals("最后一个景点", command.targetName());

        ItineraryAdjustmentService.PositionSpec spec =
                ItineraryAdjustmentService.positionSpecOf(command.targetName());
        assertEquals(-1, spec.position());
        assertEquals("visit", spec.itemType());
    }

    @Test
    void expandsVagueRemoveIntoStandardCommand() {
        assertEquals("第2天删掉2个点位",
                ItineraryAdjustmentService.normalizeVagueRemove("第二天的景点太多了，帮我删掉两个"));
        assertEquals("第1天删掉1个点位",
                ItineraryAdjustmentService.normalizeVagueRemove("第一天太满了，删掉一个景点"));
        assertEquals("帮我安排一下",
                ItineraryAdjustmentService.normalizeVagueRemove("帮我安排一下"));

        ItineraryAdjustmentService.Command parsed = ItineraryAdjustmentService.parse(
                ItineraryAdjustmentService.normalizeVagueRemove("第二天的景点太多了，帮我删掉两个"));
        assertEquals(ItineraryAdjustmentService.Action.REMOVE_POINTS, parsed.action());
        assertEquals(2, parsed.dayIndex());
        assertEquals(2, parsed.count());
    }
}
