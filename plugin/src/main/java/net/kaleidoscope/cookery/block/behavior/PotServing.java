package net.kaleidoscope.cookery.block.behavior;

import net.kaleidoscope.cookery.recipe.FoodRecipeManager;
import net.momirealms.craftengine.core.util.Key;

import java.util.Objects;

/** Finished-pot output consumes exact held IDs or actual members of a declared tag, never their underlying vanilla material. */
final class PotServing {
    private PotServing() {}

    static boolean matches(Key carrier, Key heldItem) {
        return Objects.equals(carrier, heldItem);
    }


    static boolean matches(Key carrier, Key tag, Key heldItem) {
        return tag == null ? matches(carrier, heldItem) : FoodRecipeManager.matchesServingTag(tag, heldItem);
    }

    // 按主手盛装容器数量计算本次可盛出份数：手中有几个匹配容器就盛出几份，不强迫一次端完整锅；
    // 剩余份数由 PotController.consumeResult 留在锅内（与汤锅、发射器一致）。carrier 为空表示空手取出，一次取完。
    static int servablePortions(Key carrier, Key tag, Key heldItem, int heldCount, int portions) {
        if (!matches(carrier, tag, heldItem) || portions <= 0) return 0;
        if (carrier == null) return portions;
        return heldCount > 0 ? Math.min(portions, heldCount) : 0;
    }
}
