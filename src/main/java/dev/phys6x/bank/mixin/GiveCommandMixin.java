package dev.phys6x.bank.mixin;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.item.ItemInput;
import net.minecraft.server.commands.GiveCommand;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collection;

@Mixin(value = GiveCommand.class, remap = false)
public abstract class GiveCommandMixin {
    @Inject(method = "giveItem", at = @At("RETURN"), remap = false)
    private static void minecraftBank$recordSelfGive(
            CommandSourceStack source,
            ItemInput input,
            Collection<ServerPlayer> targets,
            int count,
            CallbackInfoReturnable<Integer> cir
    ) {
        // getPlayer() is the command executor in current 26.3 mappings.
        ServerPlayer issuer = source.getPlayer();
        if (issuer == null || cir.getReturnValueI() <= 0) return;

        Item item = input.item().value();
        for (ServerPlayer target : targets) {
            if (issuer.getUUID().equals(target.getUUID())) {
                dev.phys6x.bank.MinecraftBank.recordAutomaticGive(target, item, count);
            }
        }
    }
}
