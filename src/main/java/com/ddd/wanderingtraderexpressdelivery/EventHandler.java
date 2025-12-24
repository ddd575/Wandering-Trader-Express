package com.ddd.wanderingtraderexpressdelivery;

import com.ddd.wanderingtraderexpressdelivery.core.Config;
import com.ddd.wanderingtraderexpressdelivery.core.WanderingTraderExpressDelivery;
import com.ddd.wanderingtraderexpressdelivery.utils.LoggerUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

import java.util.*;

/**
 * 事件处理器 - 处理玩家与钟的交互事件
 * 修复：彻底解决需要多次点击才能打开GUI的问题
 * 修正：添加防重复机制，防止同一tick内重复处理同一玩家的事件
 * 修改：支持自定义消耗物品，显示具体需求物品
 */
public class EventHandler {

    // 基于时间戳的防重复 - 记录玩家最后一次处理的时间
    private final Map<UUID, Long> lastProcessTime = new WeakHashMap<>();
    private static final long MIN_PROCESS_INTERVAL = 100; // 最小处理间隔100毫秒

    @SubscribeEvent
    public void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        Player player = event.getEntity();
        Level level = player.level();

        // 只在服务器端处理
        if (level.isClientSide()) {
            return;
        }

        // 检查所有交互条件
        if (!isValidInteraction(player, level, event)) {
            return;
        }

        UUID playerId = player.getUUID();
        long currentTime = System.currentTimeMillis();

        // 防重复检查 - 检查处理时间间隔
        synchronized (lastProcessTime) {
            Long lastTime = lastProcessTime.get(playerId);
            if (lastTime != null && (currentTime - lastTime) < MIN_PROCESS_INTERVAL) {
                LoggerUtil.debug("跳过快速重复点击: 玩家={}, 间隔={}ms",
                        player.getName().getString(), currentTime - lastTime);
                return;
            }
            lastProcessTime.put(playerId, currentTime);
        }

        // 取消事件，防止钟被正常使用
        event.setCanceled(true);

        // 立即打开交易选择GUI
        LoggerUtil.info("玩家尝试打开交易GUI: 玩家={}", player.getName().getString());
        WanderingTraderExpressDelivery.tradeManager.openTradeSelectionGUI(player);
    }

    /**
     * 验证交互是否有效
     * 修复：简化条件判断，确保所有条件正确检查
     * ✅ 修改：支持自定义消耗物品，显示具体需求物品
     */
    private boolean isValidInteraction(Player player, Level level, PlayerInteractEvent.RightClickBlock event) {
        // 检查主世界
        if (!level.dimension().equals(Level.OVERWORLD)) {
            return false;
        }

        // 检查钟方块
        if (!event.getLevel().getBlockState(event.getPos()).is(Blocks.BELL)) {
            return false;
        }

        // 检查蹲下状态
        if (!player.isCrouching()) {
            return false;
        }

        // ✅ 修改：检查玩家是否持有配置要求的物品
        if (!hasRequiredCostItem(player)) {
            // 消息将在hasRequiredCostItem方法中发送
            return false;
        }

        LoggerUtil.debug("交互验证通过: 玩家={}", player.getName().getString());
        return true;
    }

    /**
     * ✅ 修改：检查玩家是否持有配置要求的物品
     * 如果玩家没有持有任何配置中的物品，发送详细需求消息
     * @param player 玩家实例
     * @return 是否持有要求的物品
     */
    private boolean hasRequiredCostItem(Player player) {
        // 使用Config中的辅助方法检查玩家是否持有任何配置物品
        if (Config.hasAnyCostItem(player)) {
            return true;
        }

        // 玩家没有持有任何配置物品，发送详细需求消息
        String requiredItems = Config.getRequiredCostItemsDisplayString();
        player.displayClientMessage(
                Component.translatable("message.wandering_trader_express_delivery.need_cost_item_detail", requiredItems),
                false
        );

        LoggerUtil.debug("玩家未持有配置中指定的消耗物品，需要: {}", requiredItems);
        return false;
    }
}