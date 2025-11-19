package com.ddd.wanderingtraderexpressdelivery.manager;

import com.ddd.wanderingtraderexpressdelivery.core.Config;
import com.ddd.wanderingtraderexpressdelivery.core.WanderingTraderExpressDelivery;
import com.ddd.wanderingtraderexpressdelivery.utils.CommonUtils;
import com.ddd.wanderingtraderexpressdelivery.delivery.DeliveryManager;
import com.ddd.wanderingtraderexpressdelivery.utils.LoggerUtil;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.network.chat.Component;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.EntityType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.NbtAccounter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static com.ddd.wanderingtraderexpressdelivery.utils.RareItemGenerator.generateRareItem;

/**
 * 交易管理器 - 处理交易物品列表生成和GUI
 * 优化：极致简化代码结构，去除所有冗余，提高可读性和维护性
 * 修正：确保交易列表冷却机制正确运行
 * 修改：移除消失时间保存，由 PendingDisappearanceManager 统一管理所有消失事件
 */
public class TradeManager {
    // 数据存储
    private final Map<UUID, TradeListData> playerTradeLists = new HashMap<>();
    private final Set<String> usedTradeListIds = new HashSet<>();

    // 常量配置
    private static final int GUI_SLOT_COUNT = 54;
    private static final int CLOCK_SLOT = 53;
    private static final int MAX_TRADE_ITEMS = CLOCK_SLOT; // 53个物品槽位

    public TradeManager() {}

    /**
     * 交易列表数据类 - 封装冷却时间计算逻辑
     */
    public static class TradeListData {
        public final List<ItemStack> tradeItems;
        public final long generationTime;   // 开始时间（绝对时间）
        public final long cooldownTicks;    // 冷却时长（相对时间）
        public final String tradeListId;    // 交易列表唯一ID

        public TradeListData(List<ItemStack> tradeItems, long generationTime, long cooldownTicks, String tradeListId) {
            this.tradeItems = tradeItems;
            this.generationTime = generationTime;
            this.cooldownTicks = cooldownTicks;
            this.tradeListId = tradeListId;
        }

        /** 计算过期时间 */
        public long getExpireTime() {
            return generationTime + cooldownTicks;
        }

        /** 获取剩余时间 */
        public long getRemainingTime(long currentTime) {
            return getExpireTime() - currentTime;
        }

        /** 获取相对消失时间（用于保存） */
        public long getRelativeDisappearTime(long currentTime) {
            return getRemainingTime(currentTime);
        }
    }

    // ==================== 主要业务方法 ====================

    /**
     * 打开交易选择GUI - 主入口方法
     */
    public void openTradeSelectionGUI(Player player) {
        if (player.level().isClientSide()) return;

        UUID playerId = player.getUUID();

        if (hasActiveDelivery(playerId)) {
            sendPlayerMessage(player, "message.wandering_trader_express_delivery.active_delivery", net.minecraft.ChatFormatting.RED);
            return;
        }

        processTradeListForPlayer(playerId, player);
    }

    /**
     * 处理玩家的交易列表逻辑
     */
    private void processTradeListForPlayer(UUID playerId, Player player) {
        long currentTime = CommonUtils.getCurrentWorldTime();
        TradeListData tradeData = playerTradeLists.get(playerId);

        if (tradeData == null || isTradeListExpired(playerId, currentTime)) {
            generateNewTradeList(playerId, player, currentTime);
            tradeData = playerTradeLists.get(playerId);
        }

        if (tradeData != null) {
            openTradeGUI(player, tradeData, currentTime);
        } else {
            sendPlayerMessage(player, "message.wandering_trader_express_delivery.trade_list_failed", net.minecraft.ChatFormatting.RED);
        }
    }

    /**
     * 生成新的交易列表
     */
    private void generateNewTradeList(UUID playerId, Player player, long currentTime) {
        removePlayerTradeList(playerId); // 清理旧数据

        List<ItemStack> tradeItems = generateTradeList(player);
        long cooldownTicks = Config.minutesToTicks(Config.getHalfDeliveryDisappearTime());
        String tradeListId = generateUniqueTradeListId();

        TradeListData tradeData = new TradeListData(tradeItems, currentTime, cooldownTicks, tradeListId);
        playerTradeLists.put(playerId, tradeData);

        // 注册消失事件 - 类型1（交易列表过期）
        long expireTime = tradeData.getExpireTime();
        WanderingTraderExpressDelivery.pendingDisappearanceManager.addPendingDisappearance(playerId, expireTime, 1);

        LoggerUtil.info("生成新交易列表: 玩家={}, 物品={}, 冷却={} ticks",
                playerId, tradeItems.size(), cooldownTicks);
    }

    /**
     * 生成交易物品列表
     * 修改：为稀有快递添加稀有物品
     */
    private List<ItemStack> generateTradeList(Player player) {
        if (player.level().isClientSide()) return Collections.emptyList();

        ServerLevel level = (ServerLevel) player.level();
        Set<String> uniqueItemIds = new HashSet<>();
        List<ItemStack> uniqueItems = new ArrayList<>();

        // 生成4个流浪商人获取交易物品
        for (int i = 0; i < 4; i++) {
            processTraderOffers(level, uniqueItemIds, uniqueItems);
        }

        // 为稀有快递添加稀有物品
        if (WanderingTraderExpressDelivery.deliveryManager.activeDeliveries.containsKey(player.getUUID())) {
            DeliveryManager.DeliveryData delivery = WanderingTraderExpressDelivery.deliveryManager.activeDeliveries.get(player.getUUID());
            if (delivery.isRareDelivery) {
                ItemStack rareItem = generateRareItem();
                if (!rareItem.isEmpty()) {
                    uniqueItems.add(rareItem);
                    LoggerUtil.info("为稀有快递添加稀有交易物品: {}", rareItem.getItem().getDescriptionId());
                }
            }
        }

        // 按物品ID排序
        uniqueItems.sort(Comparator.comparing(stack -> stack.getItem().getDescriptionId()));

        LoggerUtil.debug("交易列表生成: {}个物品", uniqueItems.size());
        return uniqueItems;
    }

    /**
     * 向流浪商人添加交易物品
     * 修改：为稀有物品设置64个绿宝石的价格
     */
    private void addTradeItemToTrader(WanderingTrader trader, ItemStack item, boolean isRareItem) {
        MerchantOffers offers = trader.getOffers();
        Random random = new Random();

        int price;
        if (isRareItem) {
            price = 64; // 稀有物品固定64个绿宝石
        } else {
            price = 4 + random.nextInt(7); // 普通物品4-10个绿宝石
        }

        net.minecraft.world.item.trading.ItemCost cost =
                new net.minecraft.world.item.trading.ItemCost(Items.EMERALD, price);

        MerchantOffer offer = new MerchantOffer(cost, item.copy(), 5, 0, 0.0f);
        offers.add(offer);

        if (isRareItem) {
            LoggerUtil.debug("添加稀有物品交易: {} - {}绿宝石",
                    item.getItem().getDescriptionId(), price);
        }
    }

    /**
     * 处理单个商人的交易物品
     */
    private void processTraderOffers(ServerLevel level, Set<String> uniqueItemIds, List<ItemStack> uniqueItems) {
        WanderingTrader trader = new WanderingTrader(EntityType.WANDERING_TRADER, level);
        trader.setPos(0, 100, 0); // 使用固定位置，反正马上移除

        try {
            level.addFreshEntity(trader);
            extractUniqueOffers(trader, uniqueItemIds, uniqueItems);
        } finally {
            trader.discard();
        }
    }

    /**
     * 提取商人的唯一交易物品
     */
    private void extractUniqueOffers(WanderingTrader trader, Set<String> uniqueItemIds, List<ItemStack> uniqueItems) {
        MerchantOffers offers = trader.getOffers();
        if (offers == null) return;

        for (MerchantOffer offer : offers) {
            ItemStack result = offer.getResult();
            if (!result.isEmpty()) {
                String itemId = result.getItem().getDescriptionId();
                if (uniqueItemIds.add(itemId)) {
                    uniqueItems.add(result.copy());
                }
            }
        }
    }

    /**
     * 打开交易GUI
     */
    private void openTradeGUI(Player player, TradeListData tradeData, long currentTime) {
        if (!(player instanceof ServerPlayer serverPlayer)) return;

        try {
            SimpleContainer container = createTradeContainer(tradeData, currentTime);
            MenuProvider menuProvider = new SimpleMenuProvider(
                    (containerId, playerInventory, playerEntity) ->
                            new TradeMenu(containerId, playerInventory, container, player.getUUID(), this),
                    Component.translatable("gui.wandering_trader_express_delivery.trade_selection")
            );

            serverPlayer.openMenu(menuProvider);
            LoggerUtil.info("打开交易GUI: {}", player.getName().getString());
        } catch (Exception e) {
            LoggerUtil.error("打开交易GUI失败: {}", player.getName().getString(), e);
            sendPlayerMessage(player, "message.wandering_trader_express_delivery.trade_gui_failed", net.minecraft.ChatFormatting.RED);
        }
    }

    /**
     * 创建交易容器
     */
    private SimpleContainer createTradeContainer(TradeListData tradeData, long currentTime) {
        SimpleContainer container = new NonInteractiveContainer(GUI_SLOT_COUNT);

        // 添加交易物品
        addTradeItemsToContainer(container, tradeData.tradeItems);

        // 添加信息时钟
        container.setItem(CLOCK_SLOT, createInfoClock(tradeData, currentTime));

        return container;
    }

    /**
     * 添加交易物品到容器
     */
    private void addTradeItemsToContainer(SimpleContainer container, List<ItemStack> tradeItems) {
        for (int i = 0; i < Math.min(tradeItems.size(), MAX_TRADE_ITEMS); i++) {
            ItemStack stack = tradeItems.get(i).copy();
            stack.setCount(1);
            container.setItem(i, stack);
        }
    }

    /**
     * 创建信息时钟
     */
    private ItemStack createInfoClock(TradeListData tradeData, long currentTime) {
        ItemStack clock = new ItemStack(Items.CLOCK);
        long remainingTime = tradeData.getRemainingTime(currentTime);

        Component displayText = (remainingTime <= 0) ?
                Component.translatable("gui.wandering_trader_express_delivery.trade_list_ready") :
                createCooldownMessage(remainingTime);

        clock.set(DataComponents.CUSTOM_NAME, displayText);
        return clock;
    }

    /**
     * 创建冷却时间消息
     */
    private Component createCooldownMessage(long remainingTime) {
        long remainingSeconds = remainingTime / 20;
        long minutes = remainingSeconds / 60;
        long seconds = remainingSeconds % 60;
        return Component.translatable("gui.wandering_trader_express_delivery.cooldown_remaining", minutes, seconds);
    }

    /**
     * 处理GUI物品点击
     */
    public void handleTradeItemClick(Player player, int slot, ItemStack clickedItem) {
        if (player.level().isClientSide() || slot == CLOCK_SLOT || clickedItem.isEmpty()) {
            return;
        }

        if (hasActiveDelivery(player.getUUID())) {
            sendPlayerMessage(player, "message.wandering_trader_express_delivery.active_delivery_new", net.minecraft.ChatFormatting.RED);
            return;
        }

        startDelivery(player, clickedItem.copy());
    }

    /**
     * 开始快递
     */
    private void startDelivery(Player player, ItemStack selectedItem) {
        try {
            WanderingTraderExpressDelivery.deliveryManager.startDelivery(player, selectedItem);
            player.closeContainer();
        } catch (Exception e) {
            LoggerUtil.error("开始快递失败", e);
            sendPlayerMessage(player, "message.wandering_trader_express_delivery.delivery_failed", net.minecraft.ChatFormatting.RED);
        }
    }

    // ==================== 工具方法 ====================

    /**
     * 检查玩家是否有未过期的快递（包括活跃快递和冷却中的快递）
     * 修正：同时检查活跃快递和快递冷却状态
     */
    private boolean hasActiveDelivery(UUID playerId) {
        // 检查是否有活跃快递
        boolean hasActive = WanderingTraderExpressDelivery.deliveryManager.activeDeliveries.containsKey(playerId);

        // 检查是否有快递冷却（类型2消失事件）
        boolean hasCooling = hasDeliveryCooling(playerId);

        if (hasActive || hasCooling) {
            LoggerUtil.debug("玩家有活跃快递或处于冷却期: 玩家={}, 活跃={}, 冷却={}",
                    playerId, hasActive, hasCooling);
            return true;
        }

        return false;
    }

    /**
     * 检查玩家是否有快递冷却（类型2消失事件）
     * 新增：通过检查待消失事件管理器判断是否处于快递冷却期
     */
    private boolean hasDeliveryCooling(UUID playerId) {
        try {
            // 获取类型2（快递冷却）的消失事件队列
            var disappearanceQueues = WanderingTraderExpressDelivery.pendingDisappearanceManager.getDisappearanceQueues();
            var queue2 = disappearanceQueues.get(2);

            if (queue2 != null) {
                long currentTime = CommonUtils.getCurrentWorldTime();

                // 检查是否有该玩家的未过期类型2事件
                for (var event : queue2) {
                    if (event.playerId.equals(playerId) && currentTime < event.disappearTime) {
                        LoggerUtil.debug("玩家处于快递冷却期: 玩家={}, 剩余时间={}",
                                playerId, event.disappearTime - currentTime);
                        return true;
                    }
                }
            }
        } catch (Exception e) {
            LoggerUtil.error("检查快递冷却状态时出错: 玩家={}", playerId, e);
        }

        return false;
    }

    /**
     * 检查玩家是否有交易列表
     */
    public boolean hasTradeList(UUID playerId) {
        TradeListData tradeData = playerTradeLists.get(playerId);
        if (tradeData == null) return false;

        long currentTime = CommonUtils.getCurrentWorldTime();
        long remainingTime = tradeData.getRemainingTime(currentTime);

        if (remainingTime <= 0) {
            removePlayerTradeList(playerId);
            return false;
        }

        return true;
    }

    /**
     * 检查交易列表是否过期
     */
    private boolean isTradeListExpired(UUID playerId, long currentTime) {
        TradeListData tradeData = playerTradeLists.get(playerId);
        if (tradeData == null) return true;

        long remainingTime = tradeData.getRemainingTime(currentTime);
        boolean expired = remainingTime <= 0;

        if (expired) {
            LoggerUtil.info("交易列表过期: 玩家={}, ID={}", playerId, tradeData.tradeListId);
            removePlayerTradeList(playerId);
        }

        return expired;
    }

    /**
     * 生成唯一交易列表ID
     */
    private String generateUniqueTradeListId() {
        String tradeListId;
        do {
            tradeListId = UUID.randomUUID().toString();
        } while (usedTradeListIds.contains(tradeListId));

        usedTradeListIds.add(tradeListId);
        return tradeListId;
    }

    /**
     * 移除玩家的交易列表
     */
    public void removePlayerTradeList(UUID playerId) {
        TradeListData tradeData = playerTradeLists.get(playerId);
        if (tradeData == null) return;

        // 清理所有相关数据
        usedTradeListIds.remove(tradeData.tradeListId);
        playerTradeLists.remove(playerId);
        WanderingTraderExpressDelivery.pendingDisappearanceManager.removePendingDisappearance(playerId, 1);

        LoggerUtil.info("移除交易列表: 玩家={}, ID={}", playerId, tradeData.tradeListId);
    }

    /**
     * 发送玩家消息
     */
    private void sendPlayerMessage(Player player, String translationKey, net.minecraft.ChatFormatting color) {
        player.displayClientMessage(Component.translatable(translationKey).withStyle(color), false);
    }

    /**
     * 更新GUI时钟显示
     */
    public void updateClockDisplay(Player player, SimpleContainer container) {
        if (player.level().isClientSide()) return;

        UUID playerId = player.getUUID();
        TradeListData tradeData = playerTradeLists.get(playerId);

        if (tradeData != null) {
            long currentTime = player.level().getGameTime();
            container.setItem(CLOCK_SLOT, createInfoClock(tradeData, currentTime));
        }
    }

    // ==================== 数据持久化方法 ====================

    /**
     * 加载交易列表数据
     * 修改：不再从交易列表数据中加载消失时间
     * 新增：消失时间由 PendingDisappearanceManager 统一加载
     */
    public void loadData() {
        try {
            ServerLevel overworld = CommonUtils.getOverworld();
            if (overworld == null) return;

            Path dataFile = getDataFilePath(overworld);
            if (!isValidDataFile(dataFile)) {
                clearTradeData();
                return;
            }

            CompoundTag rootTag = net.minecraft.nbt.NbtIo.readCompressed(dataFile, NbtAccounter.unlimitedHeap());
            ListTag playerList = rootTag.getList("playerTradeLists", Tag.TAG_COMPOUND);

            if (playerList.isEmpty()) {
                clearTradeData();
                return;
            }

            loadAllPlayerTradeLists(playerList, overworld.getGameTime());
        } catch (IOException e) {
            LoggerUtil.error("加载交易列表数据失败", e);
        }
    }

    /**
     * 获取数据文件路径
     */
    private Path getDataFilePath(ServerLevel overworld) {
        return CommonUtils.getModDataDir(overworld).resolve("trade_lists.dat");
    }

    /**
     * 检查数据文件是否有效
     */
    private boolean isValidDataFile(Path dataFile) throws IOException {
        return Files.exists(dataFile) && Files.size(dataFile) > 0;
    }

    /**
     * 加载所有玩家交易列表
     */
    private void loadAllPlayerTradeLists(ListTag playerList, long currentTime) {
        int success = 0, expired = 0, duplicate = 0;

        for (int i = 0; i < playerList.size(); i++) {
            LoadResult result = loadSinglePlayerTradeList(playerList.getCompound(i), currentTime);
            switch (result) {
                case SUCCESS -> success++;
                case EXPIRED -> expired++;
                case DUPLICATE -> duplicate++;
            }
        }

        LoggerUtil.info("交易列表加载: 成功={}, 过期={}, 重复={}", success, expired, duplicate);
    }

    /**
     * 加载单个玩家交易列表
     * 修改：不再从保存的数据中恢复消失时间
     * 新增：消失时间由 PendingDisappearanceManager 统一管理
     */
    private LoadResult loadSinglePlayerTradeList(CompoundTag playerTag, long currentTime) {
        UUID playerId = playerTag.getUUID("playerId");
        // 不再从交易列表数据中加载消失时间
        String tradeListId = playerTag.getString("tradeListId");

        if (usedTradeListIds.contains(tradeListId)) {
            LoggerUtil.debug("🔄 跳过重复的交易列表ID: {}", tradeListId);
            return LoadResult.DUPLICATE;
        }

        List<ItemStack> tradeItems = loadTradeItems(playerTag);

        // 注意：这里不再从保存的数据中恢复消失时间
        // 交易列表的消失时间应该由游戏逻辑重新计算或通过 PendingDisappearanceManager 恢复

        // 创建新的交易列表数据，使用默认的冷却时间
        long cooldownTicks = Config.minutesToTicks(Config.getHalfDeliveryDisappearTime());
        TradeListData tradeData = new TradeListData(tradeItems, currentTime, cooldownTicks, tradeListId);

        playerTradeLists.put(playerId, tradeData);
        usedTradeListIds.add(tradeListId);

        // 消失事件将由 PendingDisappearanceManager 统一加载和管理
        LoggerUtil.debug("📥 加载交易列表数据: 玩家={}, 交易列表ID={}, 物品数量={}",
                playerId, tradeListId, tradeItems.size());

        return LoadResult.SUCCESS;
    }

    /**
     * 加载交易物品
     */
    private List<ItemStack> loadTradeItems(CompoundTag playerTag) {
        List<ItemStack> items = new ArrayList<>();
        ListTag itemsTag = playerTag.getList("tradeItems", Tag.TAG_COMPOUND);

        for (int i = 0; i < itemsTag.size(); i++) {
            items.add(createItemStack(itemsTag.getCompound(i)));
        }
        return items;
    }

    /**
     * 从NBT创建物品堆栈
     */
    private ItemStack createItemStack(CompoundTag itemTag) {
        if (!itemTag.contains("itemId")) return new ItemStack(net.minecraft.world.item.Items.STONE, 1);

        String itemId = itemTag.getString("itemId");
        try {
            var resourceLocation = net.minecraft.resources.ResourceLocation.parse(itemId);
            var item = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(resourceLocation);
            return (item != null) ? new ItemStack(item, 1) : new ItemStack(net.minecraft.world.item.Items.STONE, 1);
        } catch (Exception e) {
            LoggerUtil.error("加载交易物品失败: {}", itemId, e);
            return new ItemStack(net.minecraft.world.item.Items.STONE, 1);
        }
    }

    /**
     * 保存交易列表数据
     * 修改：不再保存消失时间
     * 新增：消失时间由 PendingDisappearanceManager 统一管理
     */
    public void saveData() {
        try {
            ServerLevel overworld = CommonUtils.getOverworld();
            if (overworld == null) return;

            CompoundTag rootTag = new CompoundTag();
            rootTag.put("playerTradeLists", createSaveData(overworld.getGameTime()));

            net.minecraft.nbt.NbtIo.writeCompressed(rootTag, getDataFilePath(overworld));
            LoggerUtil.info("交易列表保存: {}个玩家", playerTradeLists.size());
        } catch (IOException e) {
            LoggerUtil.error("保存交易列表数据失败", e);
        }
    }

    /**
     * 创建保存数据
     */
    private ListTag createSaveData(long currentTime) {
        ListTag playerList = new ListTag();

        for (Map.Entry<UUID, TradeListData> entry : playerTradeLists.entrySet()) {
            CompoundTag playerTag = createPlayerSaveTag(entry.getKey(), entry.getValue(), currentTime);
            if (playerTag != null) {
                playerList.add(playerTag);
            }
        }

        return playerList;
    }

    /**
     * 创建玩家保存标签
     * 修改：不再保存消失时间
     * 新增：消失时间由 PendingDisappearanceManager 统一管理
     */
    private CompoundTag createPlayerSaveTag(UUID playerId, TradeListData tradeData, long currentTime) {
        // 不再保存消失时间，因为现在由 PendingDisappearanceManager 统一管理
        // 只检查是否过期，过期的数据不保存
        long relativeTime = tradeData.getRelativeDisappearTime(currentTime);
        if (relativeTime <= 0) return null;

        CompoundTag tag = new CompoundTag();
        tag.putUUID("playerId", playerId);
        // 移除：不再保存消失时间 tag.putLong("relativeDisappearTime", relativeTime);
        tag.putString("tradeListId", tradeData.tradeListId);
        tag.put("tradeItems", createItemsSaveTag(tradeData.tradeItems));

        LoggerUtil.debug("💾 保存交易列表数据: 玩家={}, 交易列表ID={}, 物品数量={}",
                playerId, tradeData.tradeListId, tradeData.tradeItems.size());

        return tag;
    }

    /**
     * 创建物品保存标签
     */
    private ListTag createItemsSaveTag(List<ItemStack> tradeItems) {
        ListTag itemsTag = new ListTag();

        for (ItemStack stack : tradeItems) {
            if (!stack.isEmpty()) {
                CompoundTag itemTag = new CompoundTag();
                itemTag.putString("itemId", net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
                itemsTag.add(itemTag);
            }
        }

        return itemsTag;
    }

    /**
     * 清理交易数据
     */
    private void clearTradeData() {
        playerTradeLists.clear();
        usedTradeListIds.clear();
        LoggerUtil.info("清空交易列表数据");
    }

    /**
     * 清理损坏的数据文件
     */
    public void cleanupCorruptedData() {
        try {
            ServerLevel overworld = CommonUtils.getOverworld();
            if (overworld == null) return;

            Path dataFile = getDataFilePath(overworld);
            if (!Files.exists(dataFile)) return;

            try {
                net.minecraft.nbt.NbtIo.readCompressed(dataFile, NbtAccounter.unlimitedHeap());
                LoggerUtil.info("数据文件验证成功");
            } catch (Exception e) {
                LoggerUtil.warn("数据文件损坏，删除重建");
                Files.deleteIfExists(dataFile);
                clearTradeData();
            }
        } catch (IOException e) {
            LoggerUtil.error("清理损坏数据失败", e);
        }
    }

    // ==================== 内部类和枚举 ====================

    /**
     * 非交互式容器 - 防止玩家移动物品
     */
    private static class NonInteractiveContainer extends SimpleContainer {
        public NonInteractiveContainer(int size) {
            super(size);
        }

        @Override public boolean canPlaceItem(int slot, ItemStack stack) { return false; }
        @Override public ItemStack removeItem(int slot, int amount) { return ItemStack.EMPTY; }
        @Override public ItemStack removeItemNoUpdate(int slot) { return ItemStack.EMPTY; }
    }

    /**
     * 加载结果枚举
     */
    private enum LoadResult { SUCCESS, EXPIRED, DUPLICATE }

    /**
     * 交易菜单类 - 防止物品转移
     */
    public static class TradeMenu extends ChestMenu {
        private final UUID playerId;
        private final TradeManager tradeManager;
        private final net.minecraft.world.entity.player.Inventory playerInventoryRef;
        private long lastUpdateTime = 0;
        private static final long UPDATE_INTERVAL = 20;

        public TradeMenu(int containerId, net.minecraft.world.entity.player.Inventory playerInventory,
                         SimpleContainer container, UUID playerId, TradeManager tradeManager) {
            super(MenuType.GENERIC_9x6, containerId, playerInventory, container, 6);
            this.playerId = playerId;
            this.tradeManager = tradeManager;
            this.playerInventoryRef = playerInventory;
        }

        @Override
        public boolean stillValid(Player player) {
            return true;
        }

        @Override
        public void clicked(int slotId, int button, net.minecraft.world.inventory.ClickType clickType, Player player) {
            if (slotId >= 0 && slotId < CLOCK_SLOT && !getSlot(slotId).getItem().isEmpty()) {
                if (clickType == net.minecraft.world.inventory.ClickType.PICKUP && button == 0) {
                    WanderingTraderExpressDelivery.tradeManager.handleTradeItemClick(player, slotId, getSlot(slotId).getItem());
                }
                return;
            }
            super.clicked(slotId, button, clickType, player);
        }

        @Override
        public ItemStack quickMoveStack(Player player, int slot) {
            return ItemStack.EMPTY;
        }

        @Override
        public boolean canTakeItemForPickAll(ItemStack stack, Slot slot) {
            return false;
        }

        @Override
        public boolean canDragTo(Slot slot) {
            return false;
        }

        @Override
        public void broadcastChanges() {
            super.broadcastChanges();
            updateClockDisplay();
        }

        // 在需要生成稀有物品的地方调用
        ItemStack rareItem = generateRareItem();

        /**
         * 更新时钟显示
         */
        private void updateClockDisplay() {
            long currentTime = System.currentTimeMillis();
            if (currentTime - lastUpdateTime > UPDATE_INTERVAL * 50) {
                if (tradeManager != null && playerInventoryRef != null) {
                    Player player = playerInventoryRef.player;
                    if (player != null) {
                        tradeManager.updateClockDisplay(player, (SimpleContainer) getSlot(0).container);
                    }
                }
                lastUpdateTime = currentTime;
            }
        }
    }
}