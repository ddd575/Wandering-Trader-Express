package com.ddd.wanderingtraderexpressdelivery.manager;

import com.ddd.wanderingtraderexpressdelivery.core.Config;
import com.ddd.wanderingtraderexpressdelivery.core.WanderingTraderExpressDelivery;
import com.ddd.wanderingtraderexpressdelivery.utils.CommonUtils;
import com.ddd.wanderingtraderexpressdelivery.delivery.DeliveryManager;
import com.ddd.wanderingtraderexpressdelivery.utils.LoggerUtil;
import com.ddd.wanderingtraderexpressdelivery.utils.RareItemGenerator;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.*;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.network.chat.Component;

import java.util.*;

/**
 * 拦截管理器 - 处理拦截点的劫匪生成和物品管理
 * 优化：简化代码，移除所有箱子相关逻辑
 * 优化：使用公共工具类，减少代码重复
 * 新增：使用国际化翻译键，支持多语言
 * 修正：修复PendingManagementManager方法调用参数不匹配的问题
 * 修改：移除箱子相关代码，劫匪生成在拦截点正上方，物品管理交给EntityDeathListener
 * 新增：稀有快递支持，为稀有快递添加稀有物品
 * 修改：方法名从spawnChestAndBandits改为spawnBandits，更符合实际功能
 */
public class InterceptManager {

    // 配置常量
    private static final int BANDIT_COUNT_MIN = 2;
    private static final int BANDIT_COUNT_MAX = 4;

    // 存储劫匪掉落物数据：劫匪ID -> 掉落物列表
    private final Map<Integer, List<ItemStack>> banditLootMap = new HashMap<>();

    public InterceptManager() {}

    /**
     * 生成流浪商人
     * @param delivery 快递数据
     */
    public void spawnWanderingTrader(DeliveryManager.DeliveryData delivery) {
        ServerLevel level = getPlayerLevel(delivery.playerId);
        if (level == null || level.isClientSide()) {
            return;
        }

        WanderingTrader trader = new WanderingTrader(EntityType.WANDERING_TRADER, level);
        trader.setPos(delivery.destination.getX(), delivery.destination.getY(), delivery.destination.getZ());

        addTradeItemToTrader(trader, delivery);
        level.addFreshEntity(trader);

        sendArrivalMessage(delivery.playerId);
        registerTraderDisappearance(delivery.playerId, level.getGameTime(), trader);
    }

    /**
     * 生成劫匪（移除箱子相关代码）
     * 修改：劫匪生成在拦截点正上方，没有偏移
     * 修改：方法名从spawnChestAndBandits改为spawnBandits，更符合实际功能
     * @param delivery 快递数据
     */
    public void spawnBandits(DeliveryManager.DeliveryData delivery) {
        ServerLevel level = getPlayerLevel(delivery.playerId);
        if (level == null) {
            LoggerUtil.error("无法获取玩家世界: 玩家={}", delivery.playerId);
            return;
        }

        // 修复：添加interceptPoint空值检查
        if (delivery.interceptPoint == null) {
            LoggerUtil.error("拦截点为null，无法生成劫匪: 玩家={}", delivery.playerId);
            return;
        }

        LoggerUtil.info("生成劫匪: 玩家={}, 拦截点={}, 稀有快递={}",
                delivery.playerId, delivery.interceptPoint, delivery.isRareDelivery);

        if (level.isLoaded(delivery.interceptPoint)) {
            handleLoadedInterceptPoint(delivery, level);
        } else {
            handleUnloadedInterceptPoint(delivery, level);
        }
    }

    /**
     * 处理已加载的拦截点
     * 修改：移除箱子生成，只生成劫匪
     * @param delivery 快递数据
     * @param level 服务器世界实例
     */
    private void handleLoadedInterceptPoint(DeliveryManager.DeliveryData delivery, ServerLevel level) {
        // 生成劫匪在拦截点正上方
        BlockPos spawnPos = delivery.interceptPoint.above();
        List<Integer> banditIds = spawnBandits(level, spawnPos, delivery);

        // 为劫匪设置掉落物
        setupBanditLoot(banditIds, delivery);

        registerBanditsDisappearance(delivery.playerId, level.getGameTime(), banditIds);
    }

    /**
     * 处理未加载的拦截点
     * 修正：修复PendingManagementManager方法调用参数，添加位置参数和稀有状态
     * @param delivery 快递数据
     * @param level 服务器世界实例
     */
    private void handleUnloadedInterceptPoint(DeliveryManager.DeliveryData delivery, ServerLevel level) {
        LoggerUtil.warn("拦截点未加载，延迟生成: 玩家={}, 拦截点={}, 稀有快递={}",
                delivery.playerId, delivery.interceptPoint, delivery.isRareDelivery);

        // 存储拦截点数据
        WanderingTraderExpressDelivery.pendingManagementManager.storeInterceptPoint(
                delivery.playerId, delivery.interceptPoint);

        // 注册延迟生成事件 - 修正：添加位置参数和稀有状态参数
        registerDelayedGeneration(delivery.playerId, level.getGameTime(), delivery.interceptPoint, delivery.isRareDelivery);
    }

    /**
     * 注册延迟生成事件
     * 修正：添加位置参数以匹配PendingManagementManager的方法签名
     * 新增：传递稀有快递状态
     * @param playerId 玩家UUID
     * @param currentTime 当前时间（绝对时间）
     * @param interceptPoint 拦截点位置
     * @param isRareDelivery 稀有快递状态
     */
    private void registerDelayedGeneration(UUID playerId, long currentTime, BlockPos interceptPoint, boolean isRareDelivery) {
        double disappearTimeMinutes = Config.getHalfDeliveryDisappearTime();
        long disappearTime = currentTime + Config.minutesToTicks(disappearTimeMinutes);

        // 修正：添加位置参数和稀有状态参数
        WanderingTraderExpressDelivery.pendingManagementManager.addPendingManagement(
                playerId, disappearTime, 2, interceptPoint, isRareDelivery
        );

        LoggerUtil.info("注册延迟生成事件: 玩家={}, 类型=2, 位置={}, 超时时间={} ticks, 稀有快递={}",
                playerId, interceptPoint, Config.minutesToTicks(disappearTimeMinutes), isRareDelivery);
    }

    /**
     * 生成劫匪
     * 修改：劫匪生成在指定位置正上方，没有偏移
     * @param level 服务器世界实例
     * @param spawnPos 生成位置
     * @param delivery 快递数据
     * @return 劫匪ID列表
     */
    private List<Integer> spawnBandits(ServerLevel level, BlockPos spawnPos, DeliveryManager.DeliveryData delivery) {
        Random random = new Random();
        int count = BANDIT_COUNT_MIN + random.nextInt(BANDIT_COUNT_MAX - BANDIT_COUNT_MIN + 1);
        List<Integer> banditIds = new ArrayList<>();

        for (int i = 0; i < count; i++) {
            Raider bandit = createRandomBandit(level, random);
            if (bandit != null) {
                // 修改：劫匪生成在拦截点正上方，没有偏移
                bandit.setPos(spawnPos.getX() + 0.5, spawnPos.getY(), spawnPos.getZ() + 0.5);
                // 使用国际化翻译键
                bandit.setCustomName(Component.translatable("entity.wandering_trader_express_delivery.bandit"));
                bandit.setPersistenceRequired();

                level.addFreshEntity(bandit);
                banditIds.add(bandit.getId());

                LoggerUtil.info("生成劫匪: ID={}, 位置={}, 稀有快递={}", bandit.getId(), spawnPos, delivery.isRareDelivery);
            }
        }

        return banditIds;
    }

    /**
     * 为劫匪设置掉落物
     * 新增：生成流浪商人交易物品和玩家选择物品作为劫匪掉落物
     * 修改：为稀有快递添加稀有物品掉落
     * @param banditIds 劫匪ID列表
     * @param delivery 快递数据
     */
    private void setupBanditLoot(List<Integer> banditIds, DeliveryManager.DeliveryData delivery) {
        if (banditIds.isEmpty()) return;

        Random random = new Random();

        // 生成流浪商人交易物品
        List<ItemStack> traderItems = generateTraderItems(delivery, random);

        // 生成玩家选择物品
        List<ItemStack> playerItems = generatePlayerItems(delivery.selectedItem, random);

        // 为稀有快递添加稀有物品
        if (delivery.isRareDelivery) {
            ItemStack rareItem = generateRareItem();
            if (!rareItem.isEmpty()) {
                // 将稀有物品添加到交易物品列表中
                traderItems.add(rareItem);
                LoggerUtil.info("为稀有快递劫匪添加稀有物品: {}", rareItem.getItem().getDescriptionId());
            }
        }

        // 合并所有物品
        List<ItemStack> allLoot = new ArrayList<>();
        allLoot.addAll(traderItems);
        allLoot.addAll(playerItems);

        LoggerUtil.info("总掉落物生成: 交易物品={}, 玩家物品={}, 总计={}, 稀有快递={}",
                traderItems.size(), playerItems.size(), allLoot.size(), delivery.isRareDelivery);

        if (allLoot.isEmpty()) {
            LoggerUtil.warn("没有生成任何掉落物");
            return;
        }

        // 修复：确保所有物品都被分配给劫匪
        distributeLootToBandits(banditIds, allLoot, random);
    }

    /**
     * 分配掉落物给劫匪
     * 修复：确保所有物品都被分配，而不是随机选择部分物品
     * @param banditIds 劫匪ID列表
     * @param allLoot 所有掉落物
     * @param random 随机数生成器
     */
    private void distributeLootToBandits(List<Integer> banditIds, List<ItemStack> allLoot, Random random) {
        // 为每个劫匪初始化掉落物列表
        Map<Integer, List<ItemStack>> banditLootAssignments = new HashMap<>();
        for (int banditId : banditIds) {
            banditLootAssignments.put(banditId, new ArrayList<>());
        }

        // 修复：确保所有物品都被分配
        int currentBanditIndex = 0;
        for (ItemStack item : allLoot) {
            int banditId = banditIds.get(currentBanditIndex);
            banditLootAssignments.get(banditId).add(item.copy());

            // 移动到下一个劫匪，循环分配
            currentBanditIndex = (currentBanditIndex + 1) % banditIds.size();
        }

        // 保存分配结果
        for (Map.Entry<Integer, List<ItemStack>> entry : banditLootAssignments.entrySet()) {
            banditLootMap.put(entry.getKey(), entry.getValue());
            LoggerUtil.info("劫匪掉落物分配: ID={}, 物品数量={}",
                    entry.getKey(), entry.getValue().size());
        }

        LoggerUtil.info("掉落物分配完成: 劫匪数量={}, 总物品数量={}",
                banditIds.size(), allLoot.size());
    }

    /**
     * 生成流浪商人交易物品
     * 修改：为稀有快递的流浪商人添加稀有物品交易
     * @param delivery 快递数据
     * @param random 随机数生成器
     * @return 交易物品列表
     */
    private List<ItemStack> generateTraderItems(DeliveryManager.DeliveryData delivery, Random random) {
        List<ItemStack> traderItems = new ArrayList<>();

        // 修复：通过玩家ID获取ServerLevel，而不是从ItemStack获取
        ServerLevel level = getPlayerLevel(delivery.playerId);
        if (level == null) {
            LoggerUtil.error("无法获取玩家世界，无法生成临时流浪商人: 玩家={}", delivery.playerId);
            return new ArrayList<>();
        }

        WanderingTrader tempTrader = new WanderingTrader(EntityType.WANDERING_TRADER, level);
        MerchantOffers offers = tempTrader.getOffers();

        if (offers != null && !offers.isEmpty()) {
            int types = 2 + random.nextInt(3); // 2-4种物品
            types = Math.min(types, offers.size());

            LoggerUtil.info("生成交易物品: 种类数量={}, 总交易数={}, 稀有快递={}",
                    types, offers.size(), delivery.isRareDelivery);

            // 随机选择不重复的交易
            Set<Integer> usedOffers = new HashSet<>();
            for (int i = 0; i < types; i++) {
                int offerIndex;
                do {
                    offerIndex = random.nextInt(offers.size());
                } while (usedOffers.contains(offerIndex) && usedOffers.size() < offers.size());
                usedOffers.add(offerIndex);

                MerchantOffer offer = offers.get(offerIndex);
                ItemStack tradeItem = offer.getResult().copy();

                if (!tradeItem.isEmpty()) {
                    int itemCount = 2 + random.nextInt(3); // 2-4个
                    tradeItem.setCount(itemCount);
                    traderItems.add(tradeItem);

                    LoggerUtil.debug("生成交易物品: {} x{}",
                            tradeItem.getItem().getDescriptionId(), itemCount);
                }
            }
        } else {
            LoggerUtil.warn("流浪商人没有交易物品");
        }

        tempTrader.discard();
        return traderItems;
    }

    /**
     * 向流浪商人添加交易物品
     * 修改：为稀有快递的流浪商人添加稀有物品交易
     * @param trader 流浪商人实例
     * @param delivery 快递数据
     */
    private void addTradeItemToTrader(WanderingTrader trader, DeliveryManager.DeliveryData delivery) {
        MerchantOffers offers = trader.getOffers();
        Random random = new Random();

        // 添加玩家选择的物品
        int price = 4 + random.nextInt(7); // 4-10个绿宝石
        net.minecraft.world.item.trading.ItemCost cost =
                new net.minecraft.world.item.trading.ItemCost(Items.EMERALD, price);
        MerchantOffer offer = new MerchantOffer(cost, delivery.selectedItem.copy(), 5, 0, 0.0f);
        offers.add(offer);

        // 为稀有快递添加稀有物品交易
        if (delivery.isRareDelivery) {
            ItemStack rareItem = generateRareItem();
            if (!rareItem.isEmpty()) {
                // 稀有物品固定64个绿宝石
                net.minecraft.world.item.trading.ItemCost rareCost =
                        new net.minecraft.world.item.trading.ItemCost(Items.EMERALD, 64);
                MerchantOffer rareOffer = new MerchantOffer(rareCost, rareItem.copy(), 5, 0, 0.0f);
                offers.add(rareOffer);

                LoggerUtil.info("为稀有快递流浪商人添加稀有物品交易: {}",
                        rareItem.getItem().getDescriptionId());
            }
        }
    }

    /**
     * 生成玩家选择物品
     * 新增：生成2-5个玩家选择的物品
     * 修复：确保生成正确数量的物品
     * @param selectedItem 玩家选择的物品
     * @param random 随机数生成器
     * @return 玩家物品列表
     */
    private List<ItemStack> generatePlayerItems(ItemStack selectedItem, Random random) {
        List<ItemStack> playerItems = new ArrayList<>();

        int count = 2 + random.nextInt(4); // 2-5个
        for (int i = 0; i < count; i++) {
            ItemStack copy = selectedItem.copy();
            copy.setCount(1); // 每个物品堆叠为1
            playerItems.add(copy);
        }

        LoggerUtil.debug("生成玩家物品: {} x{}",
                selectedItem.getItem().getDescriptionId(), count);

        return playerItems;
    }

    /**
     * 获取劫匪掉落物
     * 新增：EntityDeathListener调用此方法获取劫匪掉落物
     * @param banditId 劫匪ID
     * @return 掉落物列表
     */
    public List<ItemStack> getBanditLoot(int banditId) {
        List<ItemStack> loot = banditLootMap.get(banditId);
        if (loot != null) {
            banditLootMap.remove(banditId); // 获取后移除
            LoggerUtil.info("获取劫匪掉落物: ID={}, 物品数量={}", banditId, loot.size());
        }
        return loot;
    }

    /**
     * 创建随机劫匪
     * @param level 服务器世界实例
     * @param random 随机数生成器
     * @return 劫匪实例
     */
    private Raider createRandomBandit(ServerLevel level, Random random) {
        double chance = random.nextDouble();

        if (chance < 0.4) {
            return createPillager(level);
        } else if (chance < 0.6) {
            return createVindicator(level);
        } else if (chance < 0.8) {
            return new Witch(EntityType.WITCH, level);
        } else {
            return new Evoker(EntityType.EVOKER, level);
        }
    }

    /**
     * 创建掠夺者（永远拿着弩）
     * @param level 服务器世界实例
     * @return 掠夺者实例
     */
    private Pillager createPillager(ServerLevel level) {
        Pillager pillager = new Pillager(EntityType.PILLAGER, level);
        pillager.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.CROSSBOW));
        return pillager;
    }

    /**
     * 创建卫道士
     * @param level 服务器世界实例
     * @return 卫道士实例
     */
    private Vindicator createVindicator(ServerLevel level) {
        Vindicator vindicator = new Vindicator(EntityType.VINDICATOR, level);
        vindicator.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_AXE));
        return vindicator;
    }

    /**
     * 注册流浪商人消失事件
     * 修正：使用快递消失时间的一半作为消失时间
     * @param playerId 玩家UUID
     * @param currentTime 当前时间（绝对时间）
     * @param trader 流浪商人实例
     */
    private void registerTraderDisappearance(UUID playerId, long currentTime, WanderingTrader trader) {
        // 修正：使用快递消失时间的一半作为消失时间
        double disappearTimeMinutes = Config.getHalfDeliveryDisappearTime();
        long disappearTime = currentTime + Config.minutesToTicks(disappearTimeMinutes);

        WanderingTraderExpressDelivery.pendingDisappearanceManager.addPendingDisappearance(
                playerId, disappearTime, 3
        );

        WanderingTraderExpressDelivery.pendingDisappearanceManager.storeEntityData(
                playerId, trader.getId(), 3
        );

        LoggerUtil.debug("注册流浪商人消失事件: 玩家={}, 消失时间={} ticks ({}分钟)",
                playerId, disappearTime, disappearTimeMinutes);
    }

    /**
     * 注册劫匪消失事件
     * 修改：移除箱子消失事件，只注册劫匪消失事件
     * 修正：使用快递消失时间的一半作为消失时间
     * @param playerId 玩家UUID
     * @param currentTime 当前时间（绝对时间）
     * @param banditIds 劫匪ID列表
     */
    private void registerBanditsDisappearance(UUID playerId, long currentTime, List<Integer> banditIds) {
        // 修正：使用快递消失时间的一半作为消失时间
        double disappearTimeMinutes = Config.getHalfDeliveryDisappearTime();
        long disappearTime = currentTime + Config.minutesToTicks(disappearTimeMinutes);

        // 注册劫匪消失事件
        for (Integer banditId : banditIds) {
            WanderingTraderExpressDelivery.pendingDisappearanceManager.addPendingDisappearance(
                    playerId, disappearTime, 5
            );
            WanderingTraderExpressDelivery.pendingDisappearanceManager.storeEntityData(
                    playerId, banditId, 5
            );
        }

        LoggerUtil.debug("注册劫匪消失事件: 玩家={}, 消失时间={} ticks ({}分钟), 劫匪数量={}",
                playerId, disappearTime, disappearTimeMinutes, banditIds.size());
    }

    /**
     * 发送到达消息 - 使用国际化翻译键
     * @param playerId 玩家UUID
     */
    private void sendArrivalMessage(UUID playerId) {
        Player player = getPlayer(playerId);
        if (player != null) {
            player.displayClientMessage(
                    Component.translatable("message.wandering_trader_express_delivery.trader_arrived")
                            .withStyle(net.minecraft.ChatFormatting.GOLD),
                    false
            );
        }
    }

    /**
     * 生成稀有物品
     * @return 稀有物品堆栈
     */
    private ItemStack generateRareItem() {
        return RareItemGenerator.generateRareItem();
    }

    /**
     * 获取劫匪掉落物Map（用于外部清理）
     * 新增：提供对banditLootMap的访问，用于清理过期数据
     * @return 劫匪掉落物Map
     */
    public Map<Integer, List<ItemStack>> getBanditLootMap() {
        return banditLootMap;
    }

    // 工具方法 - 使用公共工具类替代
    private Player getPlayer(UUID playerId) {
        return CommonUtils.getPlayer(playerId);
    }

    private ServerLevel getPlayerLevel(UUID playerId) {
        return CommonUtils.getPlayerLevel(playerId);
    }
}