package dev.phys6x.bank;

import com.mojang.brigadier.Command;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

public final class MinecraftBank implements ModInitializer {
    public static final String MOD_ID = "minecraft_bank";

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
            dispatcher.register(Commands.literal("bank")
                .then(Commands.literal("help").executes(context -> {
                    context.getSource().sendSuccess(() -> Component.literal(
                        "Minecraft Bank: loans are tracked by the bank. Talk to a Bank Accountant to manage repayments."), false);
                    return Command.SINGLE_SUCCESS;
                }))
                .then(Commands.literal("status").executes(context -> {
                    if (context.getSource().getEntity() instanceof ServerPlayer player) {
                        context.getSource().sendSuccess(() -> Component.literal(
                            "Bank account for " + player.getGameProfile().getName() + ": loan ledger is ready."), false);
                    } else {
                        context.getSource().sendFailure(Component.literal("This command is for players."));
                    }
                    return Command.SINGLE_SUCCESS;
                }))
            )
        );
    }
}
