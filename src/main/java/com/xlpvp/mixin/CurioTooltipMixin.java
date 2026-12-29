package com.xlpvp.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Some accessories rebuild their own modifier lines after the standard attribute pass. */
@Mixin(ItemStack.class)
abstract class CurioTooltipMixin {
    @ModifyReturnValue(method = "getTooltipLines", at = @At("RETURN"))
    private List<Component> xlpvp$removeResistanceLines(List<Component> lines) {
        for (int i = lines.size() - 1; i > 0; --i) {
            if (xlpvp$hasResistance(lines.get(i))) lines.remove(i);
        }
        return lines;
    }

    private static boolean xlpvp$hasResistance(Component component) {
        if (component.getContents() instanceof TranslatableContents t) {
            if (t.getKey().equals(Attributes.KNOCKBACK_RESISTANCE.value().getDescriptionId())) return true;
            for (Object arg : t.getArgs()) {
                if (arg instanceof Component part && xlpvp$hasResistance(part)) return true;
            }
        }
        for (Component part : component.getSiblings()) {
            if (xlpvp$hasResistance(part)) return true;
        }
        return false;
    }
}
