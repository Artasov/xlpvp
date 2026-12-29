package com.xlpvp.mixin;

import com.google.common.collect.Multimap;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import java.util.function.Consumer;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.util.AttributeTooltipContext;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.neoforged.neoforge.common.util.AttributeUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Only the temporary tooltip map. Armor, toughness and resistance can share one modifier ID. */
@Mixin(value = AttributeUtil.class, remap = false)
abstract class ResistanceTooltipMixin {
    // Curios passes its own tooltip map directly to applyTextFor.
    @Inject(method = "applyTextFor", at = @At("HEAD"))
    private static void xlpvp$additionalModifiers(ItemStack stack, Consumer<Component> tooltip,
            Multimap<Holder<Attribute>, AttributeModifier> modifiers, AttributeTooltipContext ctx, CallbackInfo ci) {
        if (!modifiers.isEmpty()) {
            modifiers.keySet().removeIf(key -> key.value() == Attributes.KNOCKBACK_RESISTANCE.value());
        }
    }

    // Filter before NeoForge decides to add the slot heading.
    @ModifyExpressionValue(method = "applyModifierTooltips", at = @At(value = "INVOKE",
            target = "Lnet/neoforged/neoforge/common/util/AttributeUtil;getSortedModifiers(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/EquipmentSlotGroup;)Lcom/google/common/collect/Multimap;"))
    private static Multimap<Holder<Attribute>, AttributeModifier> xlpvp$hideResistance(
            Multimap<Holder<Attribute>, AttributeModifier> modifiers) {
        if (!modifiers.isEmpty()) modifiers.keySet().removeIf(key -> key.value() == Attributes.KNOCKBACK_RESISTANCE.value());
        return modifiers;
    }
}
