package com.xlpvp.mixin;

import java.util.Map;
import net.minecraft.client.resources.language.ClientLanguage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Resolve cross-mod texts once per language reload, after all namespaces and the addon pack. */
@Mixin(ClientLanguage.class)
abstract class CombatLanguageMixin {
    @ModifyArg(method = "loadFrom", index = 0, at = @At(value = "INVOKE", ordinal = 0,
            target = "Lcom/google/common/collect/ImmutableMap;copyOf(Ljava/util/Map;)Lcom/google/common/collect/ImmutableMap;"))
    private static Map<String, String> xlpvp$combatTexts(Map<String, String> strings) {
        String prefix = "xlpvp.override.";
        strings.forEach((key, text) -> {
            if (key.startsWith(prefix)) strings.replace(key.substring(prefix.length()), text);
        });
        return strings;
    }
}
