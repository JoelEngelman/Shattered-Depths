package dev.phys6x.bank;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

public final class MinecraftBank implements ModInitializer {
    public static final String MOD_ID = "minecraft_bank";
    private static final long DUE_TICKS = 3L * 24L * 60L * 60L * 20L;
    private static final Map<UUID, List<Loan>> LOANS = new HashMap<>();
    private static final AtomicInteger NEXT_ID = new AtomicInteger(1);

    private record Loan(int id, Item item, int principal, long dueAt) {
        int total() { return principal + Math.max(1, (principal + 9) / 10); }
    }

    @Override
    public void onInitialize() {
        ServerTickEvents.END_SERVER_TICK.register(this::checkDueLoans);
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
            dispatcher.register(Commands.literal("bank")
                .then(Commands.literal("help").executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal(
                        "Bank commands: /bank borrow <namespace:item> <amount>, /bank status, /bank repay <loan id>. Loans are due after 3 Minecraft days with 10% interest. Ordinary items only."), false);
                    return Command.SINGLE_SUCCESS;
                }))
                .then(Commands.literal("borrow")
                    .then(Commands.argument("item", StringArgumentType.word())
                        .then(Commands.argument("amount", IntegerArgumentType.integer(1, 64))
                            .executes(ctx -> borrow(ctx.getSource().getPlayerOrException(),
                                StringArgumentType.getString(ctx, "item"), IntegerArgumentType.getInteger(ctx, "amount"))))))
                .then(Commands.literal("status").executes(ctx -> status(ctx.getSource().getPlayerOrException())))
                .then(Commands.literal("repay")
                    .then(Commands.argument("id", IntegerArgumentType.integer(1))
                        .executes(ctx -> repay(ctx.getSource().getPlayerOrException(), IntegerArgumentType.getInteger(ctx, "id")))))
            )
        );
    }

    private int borrow(ServerPlayer player, String key, int amount) {
        Identifier id = Identifier.tryParse(key);
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            player.sendSystemMessage(Component.literal("Unknown item. Use its registry ID, e.g. minecraft:diamond."));
            return 0;
        }
        String path = id.getPath().toLowerCase();
        if (path.contains("sword") || path.contains("bow") || path.contains("crossbow") ||
            path.contains("trident") || path.contains("mace") || path.contains("arrow")) {
            player.sendSystemMessage(Component.literal("That item type is not eligible for bank loans."));
            return 0;
        }
        Item item = BuiltInRegistries.ITEM.getValue(id);
        ItemStack stack = new ItemStack(item, amount);
        if (!player.getInventory().add(stack)) {
            player.sendSystemMessage(Component.literal("Your inventory is full; make room before borrowing."));
            return 0;
        }
        int loanId = NEXT_ID.getAndIncrement();
        LOANS.computeIfAbsent(player.getUUID(), ignored -> new ArrayList<>())
            .add(new Loan(loanId, item, amount, player.level().getGameTime() + DUE_TICKS));
        player.sendSystemMessage(Component.literal("Loan #" + loanId + ": received " + amount + " " + id +
            ". Repay " + (amount + Math.max(1, (amount + 9) / 10)) + " total within 3 Minecraft days."));
        return Command.SINGLE_SUCCESS;
    }

    private int status(ServerPlayer player) {
        List<Loan> loans = LOANS.getOrDefault(player.getUUID(), List.of());
        if (loans.isEmpty()) {
            player.sendSystemMessage(Component.literal("Your bank account has no outstanding loans."));
            return Command.SINGLE_SUCCESS;
        }
        long now = player.level().getGameTime();
        for (Loan loan : loans) {
            String name = BuiltInRegistries.ITEM.getKey(loan.item()).toString();
            player.sendSystemMessage(Component.literal("Loan #" + loan.id() + ": " + loan.principal() + " " + name +
                "; repayment " + loan.total() + "; " + Math.max(0, (loan.dueAt() - now) / 24000) + " Minecraft days remaining."));
        }
        return Command.SINGLE_SUCCESS;
    }

    private int repay(ServerPlayer player, int id) {
        List<Loan> loans = LOANS.get(player.getUUID());
        if (loans == null) {
            player.sendSystemMessage(Component.literal("You have no outstanding loans."));
            return 0;
        }
        Loan loan = loans.stream().filter(l -> l.id() == id).findFirst().orElse(null);
        if (loan == null) {
            player.sendSystemMessage(Component.literal("Loan #" + id + " was not found."));
            return 0;
        }
        int total = loan.total();
        if (!player.getInventory().contains(new ItemStack(loan.item(), total))) {
            player.sendSystemMessage(Component.literal("You need " + total + " of " +
                BuiltInRegistries.ITEM.getKey(loan.item()) + " to repay loan #" + id + "."));
            return 0;
        }
        int remaining = total;
        for (int slot = 0; slot < player.getInventory().getContainerSize() && remaining > 0; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (!stack.isEmpty() && stack.is(loan.item())) {
                int take = Math.min(remaining, stack.getCount());
                stack.shrink(take);
                remaining -= take;
            }
        }
        loans.remove(loan);
        if (loans.isEmpty()) LOANS.remove(player.getUUID());
        player.sendSystemMessage(Component.literal("Loan #" + id + " fully repaid. Thank you."));
        return Command.SINGLE_SUCCESS;
    }

    private void checkDueLoans(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            List<Loan> loans = LOANS.get(player.getUUID());
            if (loans == null) continue;
            long now = player.level().getGameTime();
            for (Loan loan : loans) {
                if (now >= loan.dueAt()) {
                    player.sendSystemMessage(Component.literal("Bank notice: loan #" + loan.id() +
                        " is overdue. Use /bank status and /bank repay " + loan.id() + "."));
                }
            }
        }
    }
}
