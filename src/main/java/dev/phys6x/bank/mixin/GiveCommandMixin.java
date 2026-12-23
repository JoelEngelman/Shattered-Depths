package dev.phys6x.bank.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;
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

@Mixin(GiveCommand.class)
public abstract class GiveCommandMixin {
    @Inject(method = "giveItem", at = @At("TAIL"))
    private static void minecraftBank$recordSelfGive(
            CommandSourceStack source,
            ItemInput input,
            Collection<ServerPlayer> targets,
            int count,
            CallbackInfoReturnable<Integer> cir
    ) {
        if (!(source.getEntity() instanceof ServerPlayer issuer)) return;
        Item item = input.item().value();
        for (ServerPlayer target : targets) {
            if (issuer.getUUID().equals(target.getUUID())) {
                dev.phys6x.bank.MinecraftBank.recordAutomaticGive(target, item, count);
            }
        }
    }
}
