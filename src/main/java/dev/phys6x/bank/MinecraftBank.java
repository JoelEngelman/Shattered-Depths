package dev.phys6x.bank;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.logging.LogUtils;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Set;

public final class MinecraftBank implements ModInitializer {
    public static final String MOD_ID = "minecraft_bank";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final long THREE_DAYS = 3L * 24L * 60L * 20L;
    private static final Map<UUID, List<Loan>> LOANS = new HashMap<>();
    private static int nextId = 1;
    public static Item ACCOUNTANT_SPAWN_EGG;

    private static final class Loan {
        int id;
        String itemId;
        int principal;
        int total;
        long dueAt;
        boolean daily;
        int paid;
        long lastPaidDay = -1L;
        boolean penaltyApplied;

        Loan() {}
        Loan(int id, String itemId, int principal, long dueAt) {
            this.id = id;
            this.itemId = itemId;
            this.principal = principal;
            this.total = principal + Math.max(1, (int)Math.ceil(principal * 0.10));
            this.dueAt = dueAt;
        }
    }

    private static final class LedgerData {
        int nextId = 1;
        Map<String, List<Loan>> players = new HashMap<>();
    }

    @Override
    public void onInitialize() {
        registerSpawnEgg();
        ServerLifecycleEvents.SERVER_STARTED.register(MinecraftBank::loadLedger);
        ServerLifecycleEvents.SERVER_STOPPING.register(MinecraftBank::saveLedger);
        ServerTickEvents.END_SERVER_TICK.register(MinecraftBank::tick);
        UseEntityCallback.EVENT.register((player, level, hand, entity, hitResult) -> {
            if (!level.isClientSide() && player instanceof ServerPlayer serverPlayer
                    && entity instanceof Villager villager && villager.hasCustomName()
                    && "Bank Accountant".equals(villager.getCustomName().getString())) {
                showAccountantMenu(serverPlayer);
                return InteractionResult.SUCCESS;
            }
            return InteractionResult.PASS;
        });
        registerCommands();
    }

    private void registerSpawnEgg() {
        Identifier id = Identifier.tryParse(MOD_ID + ":accountant_spawn_egg");
        ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, id);
        ACCOUNTANT_SPAWN_EGG = net.minecraft.core.Registry.register(
            BuiltInRegistries.ITEM, id,
            new AccountantEgg(new Item.Properties().setId(key).spawnEgg(EntityTypes.VILLAGER))
        );
    }


    private static final class AccountantEgg extends SpawnEggItem {
        AccountantEgg(Item.Properties properties) {
            super(properties);
        }

        @Override
        public InteractionResult useOn(UseOnContext context) {
            var level = context.getLevel();
            if (!level.isClientSide()) {
                BlockPos pos = context.getClickedPos().relative(context.getClickedFace());
                Villager villager = EntityTypes.VILLAGER.create(level, EntitySpawnReason.SPAWN_ITEM_USE);
                if (villager != null) {
                    villager.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
                    villager.setYRot(context.getPlayer() == null ? 0.0F : context.getPlayer().getYRot());
                    villager.setCustomName(Component.literal("Bank Accountant"));
                    villager.setCustomNameVisible(true);
                    villager.setPersistenceRequired();
                    level.addFreshEntity(villager);
                    if (context.getPlayer() != null && !context.getPlayer().getAbilities().instabuild) {
                        context.getItemInHand().shrink(1);
                    }
                }
            }
            return InteractionResult.SUCCESS;
        }
    }

    private void registerCommands() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
            dispatcher.register(Commands.literal("bank")
                .then(Commands.literal("help").executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal(
                        "Bank: /bank status | /bank repay <id> | /bank repayfull <id> | /bank plan <id> daily|full | /bank accountant | /bank egg. Eligible /give-to-self items automatically become loans. 10% interest; 3 Minecraft days to repay."), false);
                    return Command.SINGLE_SUCCESS;
                }))
                .then(Commands.literal("status").executes(ctx -> status(ctx.getSource().getPlayerOrException())))
                .then(Commands.literal("repay")
                    .then(Commands.argument("id", IntegerArgumentType.integer(1))
                        .executes(ctx -> repay(ctx.getSource().getPlayerOrException(), IntegerArgumentType.getInteger(ctx, "id"), false))))
                .then(Commands.literal("repayfull")
                    .then(Commands.argument("id", IntegerArgumentType.integer(1))
                        .executes(ctx -> repay(ctx.getSource().getPlayerOrException(), IntegerArgumentType.getInteger(ctx, "id"), true))))
                .then(Commands.literal("plan")
                    .then(Commands.argument("id", IntegerArgumentType.integer(1))
                        .then(Commands.argument("type", StringArgumentType.word())
                            .executes(ctx -> setPlan(ctx.getSource().getPlayerOrException(),
                                IntegerArgumentType.getInteger(ctx, "id"), StringArgumentType.getString(ctx, "type"))))))
                .then(Commands.literal("accountant").executes(ctx -> spawnAccountant(ctx.getSource().getPlayerOrException())))
                .then(Commands.literal("egg").executes(ctx -> giveEgg(ctx.getSource().getPlayerOrException())))
            )
        );
    }

    // Called by the GiveCommand mixin only when a player gives an eligible item to themself.
    public static void recordAutomaticGive(ServerPlayer player, Item item, int amount) {
        if (amount < 1 || !isEligible(item)) return;
        String itemId = BuiltInRegistries.ITEM.getKey(item).toString();
        addLoan(player, itemId, amount, false);
        player.sendSystemMessage(Component.literal(
            "Bank loan created: " + amount + " " + itemId + ". Use /bank status to see repayment details."));
    }

    private static final Set<String> SAFE_UTILITY_ITEMS = Set.of(
        "minecraft:compass", "minecraft:clock", "minecraft:map", "minecraft:filled_map",
        "minecraft:paper", "minecraft:book", "minecraft:writable_book", "minecraft:written_book",
        "minecraft:name_tag", "minecraft:lead", "minecraft:bucket", "minecraft:water_bucket",
        "minecraft:milk_bucket", "minecraft:shears", "minecraft:spyglass", "minecraft:brush",
        "minecraft:saddle", "minecraft:torch", "minecraft:lantern", "minecraft:boat",
        "minecraft:chest_minecart", "minecraft:hopper_minecart", "minecraft:minecart",
        "minecraft:elytra", "minecraft:bundle", "minecraft:painting", "minecraft:item_frame",
        "minecraft:glow_item_frame", "minecraft:flower_pot"
    );

    private static boolean isEligible(Item item) {
        String id = BuiltInRegistries.ITEM.getKey(item).toString();
        String path = BuiltInRegistries.ITEM.getKey(item).getPath().toLowerCase();
        if (path.contains("tnt") || path.contains("bomb") || path.contains("explosive")
                || path.contains("grenade") || path.contains("rocket") || path.contains("crystal")
                || path.contains("fire_charge") || path.contains("wind_charge")) {
            return false;
        }
        if (item instanceof BlockItem) {
            return id.startsWith("minecraft:");
        }
        if (item.getDefaultInstance().get(DataComponents.FOOD) != null) {
            return true;
        }
        return SAFE_UTILITY_ITEMS.contains(id);
    }

    private static void addLoan(ServerPlayer player, String itemId, int amount, boolean daily) {
        int id = nextId++;
        Loan loan = new Loan(id, itemId, amount, player.level().getGameTime() + THREE_DAYS);
        loan.daily = daily;
        LOANS.computeIfAbsent(player.getUUID(), ignored -> new ArrayList<>()).add(loan);
        saveLedger(player.level().getServer());
    }

    private static int status(ServerPlayer player) {
        List<Loan> loans = LOANS.getOrDefault(player.getUUID(), List.of());
        if (loans.isEmpty()) {
            player.sendSystemMessage(Component.literal("Your bank account has no outstanding loans."));
            return Command.SINGLE_SUCCESS;
        }
        long now = player.level().getGameTime();
        long day = now / 24000L;
        for (Loan loan : loans) {
            int remaining = loan.total - loan.paid;
            int daysLeft = (int)Math.max(0, (loan.dueAt - now + 23999L) / 24000L);
            player.sendSystemMessage(Component.literal("Loan #" + loan.id + " | " + loan.itemId
                + " | borrowed " + loan.principal + " | total " + loan.total
                + " | remaining " + remaining + " | plan " + (loan.daily ? "daily" : "full")
                + " | " + daysLeft + " day(s) left" + (day * 24000L >= loan.dueAt ? " | OVERDUE" : "")));
        }
        return Command.SINGLE_SUCCESS;
    }

    private static int setPlan(ServerPlayer player, int id, String type) {
        Loan loan = findLoan(player, id);
        if (loan == null) {
            player.sendSystemMessage(Component.literal("Loan #" + id + " was not found."));
            return 0;
        }
        if (!type.equalsIgnoreCase("daily") && !type.equalsIgnoreCase("full")) {
            player.sendSystemMessage(Component.literal("Choose daily or full."));
            return 0;
        }
        loan.daily = type.equalsIgnoreCase("daily");
        saveLedger(player.level().getServer());
        player.sendSystemMessage(Component.literal("Loan #" + id + " repayment plan set to " + type + "."));
        return Command.SINGLE_SUCCESS;
    }

    private static int repay(ServerPlayer player, int id, boolean full) {
        Loan loan = findLoan(player, id);
        if (loan == null) {
            player.sendSystemMessage(Component.literal("Loan #" + id + " was not found."));
            return 0;
        }
        long today = player.level().getGameTime() / 24000L;
        if (loan.daily && !full && loan.lastPaidDay == today) {
            player.sendSystemMessage(Component.literal("You have already made today's instalment for loan #" + id + "."));
            return 0;
        }
        int remaining = loan.total - loan.paid;
        int due = full || !loan.daily ? remaining : Math.min(remaining, (int)Math.ceil(loan.total / 3.0));
        Item item = BuiltInRegistries.ITEM.getValue(Identifier.tryParse(loan.itemId));
        if (item == null || countItem(player, item) < due) {
            player.sendSystemMessage(Component.literal("You need " + due + " " + loan.itemId + " to make this payment."));
            return 0;
        }
        removeItems(player, item, due);
        loan.paid += due;
        loan.lastPaidDay = today;
        if (loan.paid >= loan.total) {
            LOANS.get(player.getUUID()).remove(loan);
            if (LOANS.get(player.getUUID()).isEmpty()) LOANS.remove(player.getUUID());
            player.sendSystemMessage(Component.literal("Loan #" + id + " fully repaid. Thank you."));
        } else {
            player.sendSystemMessage(Component.literal("Payment received for loan #" + id + ": " + due
                + ". Remaining: " + (loan.total - loan.paid) + "."));
        }
        saveLedger(player.level().getServer());
        return Command.SINGLE_SUCCESS;
    }

    private static Loan findLoan(ServerPlayer player, int id) {
        return LOANS.getOrDefault(player.getUUID(), List.of()).stream().filter(loan -> loan.id == id).findFirst().orElse(null);
    }

    private static int countItem(ServerPlayer player, Item item) {
        int count = 0;
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (!stack.isEmpty() && stack.is(item)) count += stack.getCount();
        }
        return count;
    }

    private static void removeItems(ServerPlayer player, Item item, int amount) {
        int remaining = amount;
        for (int slot = 0; slot < player.getInventory().getContainerSize() && remaining > 0; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (!stack.isEmpty() && stack.is(item)) {
                int take = Math.min(remaining, stack.getCount());
                stack.shrink(take);
                remaining -= take;
            }
        }
    }

    private static int spawnAccountant(ServerPlayer player) {
        Villager villager = EntityTypes.VILLAGER.create(player.level(), EntitySpawnReason.COMMAND);
        if (villager == null) {
            player.sendSystemMessage(Component.literal("Could not create the Bank Accountant."));
            return 0;
        }
        villager.setPos(player.getX() + 1.5, player.getY(), player.getZ());
        villager.setYRot(player.getYRot());
        villager.setCustomName(Component.literal("Bank Accountant"));
        villager.setCustomNameVisible(true);
        villager.setPersistenceRequired();
        player.level().addFreshEntity(villager);
        player.sendSystemMessage(Component.literal("Bank Accountant spawned. Right-click them to manage your account."));
        return Command.SINGLE_SUCCESS;
    }

    private static int giveEgg(ServerPlayer player) {
        ItemStack egg = new ItemStack(ACCOUNTANT_SPAWN_EGG);
        if (!player.getInventory().add(egg)) {
            player.sendSystemMessage(Component.literal("Your inventory is full."));
            return 0;
        }
        player.sendSystemMessage(Component.literal("Accountant spawn egg added. Place a villager, then name it 'Bank Accountant' to activate the bank interaction."));
        return Command.SINGLE_SUCCESS;
    }

    private static void showAccountantMenu(ServerPlayer player) {
        player.sendSystemMessage(Component.literal("=== BANK ACCOUNTANT ==="));
        player.sendSystemMessage(Component.literal("/bank status — view all outstanding loans"));
        player.sendSystemMessage(Component.literal("/bank repay <id> — make today's instalment or repay in full"));
        player.sendSystemMessage(Component.literal("/bank repayfull <id> — repay the remaining balance"));
        player.sendSystemMessage(Component.literal("/bank plan <id> daily|full — change repayment plan"));
    }

    private static void tick(MinecraftServer server) {
        long now = server.overworld().getGameTime();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            List<Loan> loans = LOANS.get(player.getUUID());
            if (loans == null) continue;
            for (Loan loan : loans) {
                if (now >= loan.dueAt && loan.paid < loan.total && !loan.penaltyApplied) {
                    AttributeInstance maxHealth = player.getAttribute(Attributes.MAX_HEALTH);
                    if (maxHealth != null) {
                        maxHealth.setBaseValue(Math.max(2.0, maxHealth.getBaseValue() - 2.0));
                        player.setHealth(Math.min(player.getHealth(), (float)maxHealth.getValue()));
                    }
                    loan.penaltyApplied = true;
                    player.sendSystemMessage(Component.literal("Your loan #" + loan.id
                        + " is overdue. The bank has reduced your maximum health by one heart."));
                    saveLedger(server);
                }
            }
        }
    }

    private static Path ledgerPath(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("minecraft_bank_loans.json");
    }

    private static void loadLedger(MinecraftServer server) {
        Path path = ledgerPath(server);
        if (!Files.exists(path)) return;
        try (Reader reader = Files.newBufferedReader(path)) {
            LedgerData data = GSON.fromJson(reader, LedgerData.class);
            if (data == null) return;
            nextId = Math.max(1, data.nextId);
            LOANS.clear();
            if (data.players != null) {
                for (Map.Entry<String, List<Loan>> entry : data.players.entrySet()) {
                    try { LOANS.put(UUID.fromString(entry.getKey()), entry.getValue()); }
                    catch (IllegalArgumentException ignored) { }
                }
            }
        } catch (IOException | RuntimeException exception) {
            LOGGER.error("Could not load Minecraft Bank loan data", exception);
        }
    }

    private static void saveLedger(MinecraftServer server) {
        if (server == null) return;
        LedgerData data = new LedgerData();
        data.nextId = nextId;
        for (Map.Entry<UUID, List<Loan>> entry : LOANS.entrySet()) {
            data.players.put(entry.getKey().toString(), entry.getValue());
        }
        Path path = ledgerPath(server);
        try {
            Files.createDirectories(path.getParent());
            try (Writer writer = Files.newBufferedWriter(path)) {
                GSON.toJson(data, writer);
            }
        } catch (IOException exception) {
            LOGGER.error("Could not save Minecraft Bank loan data", exception);
        }
    }
}
