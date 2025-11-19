package com.ddd.wanderingtraderexpressdelivery.core;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * 配置管理器 - 处理所有模组配置项
 * 新增：添加完整的日志输出控制开关，包括ERROR级别
 */
public class Config {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    // 配置项定义 - 使用国际化翻译键
    public static final ModConfigSpec.DoubleValue DELIVERY_DISAPPEAR_TIME = BUILDER
            .comment("快递消失时间（分钟），支持小数，最小5分钟")
            .translation("config.wandering_trader_express_delivery.delivery_disappear_time")
            .defineInRange("deliveryDisappearTime", 10.0, 5.0, 15.0);

    public static final ModConfigSpec.IntValue INTERCEPT_CHANCE = BUILDER
            .comment("拦截概率（百分比）")
            .translation("config.wandering_trader_express_delivery.intercept_chance")
            .defineInRange("interceptChance", 15, 0, 100);

    // ✅ 完整的日志输出控制开关
    public static final ModConfigSpec.BooleanValue ENABLE_DEBUG_LOGS = BUILDER
            .comment("启用调试日志输出")
            .translation("config.wandering_trader_express_delivery.enable_debug_logs")
            .define("enableDebugLogs", false);

    public static final ModConfigSpec.BooleanValue ENABLE_INFO_LOGS = BUILDER
            .comment("启用信息日志输出")
            .translation("config.wandering_trader_express_delivery.enable_info_logs")
            .define("enableInfoLogs", false);

    public static final ModConfigSpec.BooleanValue ENABLE_WARN_LOGS = BUILDER
            .comment("启用警告日志输出")
            .translation("config.wandering_trader_express_delivery.enable_warn_logs")
            .define("enableWarnLogs", false);

    public static final ModConfigSpec.BooleanValue ENABLE_ERROR_LOGS = BUILDER
            .comment("启用错误日志输出")
            .translation("config.wandering_trader_express_delivery.enable_error_logs")
            .define("enableErrorLogs", true);

    static final ModConfigSpec SPEC = BUILDER.build();

    // 配置获取方法
    public static double getDeliveryDisappearTime() {
        return DELIVERY_DISAPPEAR_TIME.get();
    }

    public static int getInterceptChance() {
        return INTERCEPT_CHANCE.get();
    }

    // ✅ 完整的日志开关获取方法
    public static boolean enableDebugLogs() {
        return ENABLE_DEBUG_LOGS.get();
    }

    public static boolean enableInfoLogs() {
        return ENABLE_INFO_LOGS.get();
    }

    public static boolean enableWarnLogs() {
        return ENABLE_WARN_LOGS.get();
    }

    public static boolean enableErrorLogs() {
        return ENABLE_ERROR_LOGS.get();
    }

    /**
     * 获取安全的快递消失时间（确保最小值为0.5分钟）
     */
    public static double getSafeDeliveryDisappearTime() {
        return getDeliveryDisappearTime();
    }

    /**
     * 获取快递消失时间的一半（用于交易列表冷却时间和箱子和劫匪的消失时间）
     */
    public static double getHalfDeliveryDisappearTime() {
        return getSafeDeliveryDisappearTime() / 2.0;
    }

    /**
     * 将分钟转换为游戏刻
     */
    public static long minutesToTicks(double minutes) {
        return (long) (minutes * 60 * 20);
    }
}