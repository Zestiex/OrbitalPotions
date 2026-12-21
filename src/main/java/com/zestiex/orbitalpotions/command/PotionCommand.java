package com.zestiex.orbitalpotions.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.zestiex.orbitalpotions.effect.EffectManager;
import com.zestiex.orbitalpotions.model.PermanentEffect;
import com.zestiex.orbitalpotions.storage.StorageManager;
import com.zestiex.orbitalpotions.storage.StorageManager.DeleteResult;
import com.zestiex.orbitalpotions.storage.StorageManager.DeleteStatus;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import io.papermc.paper.registry.RegistryKey;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

/**
 * Registers the OP-only {@code /orbital-potion} Brigadier command tree with
 * {@code add}, {@code update}, {@code delete}, and {@code permremove}.
 */
public final class PotionCommand {
    public static final String ROOT_COMMAND = "orbital-potion";

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final String PREFIX = "<gold>OrbitalPotions</gold> <dark_gray>»</dark_gray> ";

    private final Plugin plugin;
    private final StorageManager storageManager;
    private final EffectManager effectManager;

    public PotionCommand(
            @NotNull Plugin plugin,
            @NotNull StorageManager storageManager,
            @NotNull EffectManager effectManager
    ) {
        this.plugin = Objects.requireNonNull(plugin, "plugin must not be null");
        this.storageManager = Objects.requireNonNull(storageManager, "storageManager must not be null");
        this.effectManager = Objects.requireNonNull(effectManager, "effectManager must not be null");
    }

    /**
     * Builds the root {@code /orbital-potion} Brigadier command node.
     */
    public @NotNull LiteralCommandNode<CommandSourceStack> build() {
        return Commands.literal(ROOT_COMMAND)
                .requires(source -> source.getSender().isOp())
                .then(Commands.literal("add")
                        .then(Commands.argument("effect", ArgumentTypes.resource(RegistryKey.MOB_EFFECT))
                                .then(Commands.argument("level", IntegerArgumentType.integer(
                                                PermanentEffect.MIN_STRENGTH, PermanentEffect.MAX_STRENGTH))
                                        .then(Commands.argument("player", StringArgumentType.word())
                                                .suggests(this::suggestPlayers)
                                                .executes(this::executeAdd)))))
                .then(Commands.literal("update")
                        .then(Commands.argument("effect", ArgumentTypes.resource(RegistryKey.MOB_EFFECT))
                                .then(Commands.argument("level", IntegerArgumentType.integer(
                                                PermanentEffect.MIN_STRENGTH, PermanentEffect.MAX_STRENGTH))
                                        .then(Commands.argument("player", StringArgumentType.word())
                                                .suggests(this::suggestPlayers)
                                                .executes(this::executeUpdate)))))
                .then(Commands.literal("delete")
                        .then(Commands.argument("effect", ArgumentTypes.resource(RegistryKey.MOB_EFFECT))
                                .then(Commands.argument("player", StringArgumentType.word())
                                        .suggests(this::suggestPlayers)
                                        .executes(this::executeDelete))))
                .then(Commands.literal("permremove")
                        .then(Commands.argument("player", StringArgumentType.word())
                                .suggests(this::suggestPlayers)
                                .executes(this::executePermRemove)))
                .build();
    }

    private int executeAdd(CommandContext<CommandSourceStack> context) {
        CommandSender sender = context.getSource().getSender();
        PotionEffectType effectType = context.getArgument("effect", PotionEffectType.class);
        int level = IntegerArgumentType.getInteger(context, "level");
        String playerInput = StringArgumentType.getString(context, "player");

        TargetPlayer target = resolveTarget(playerInput);
        if (target == null) {
            sendError(sender, "Unknown player <yellow><input></yellow>. Use an online player name, cached offline player name, or UUID.",
                    Placeholder.unparsed("input", playerInput));
            return 0;
        }

        PermanentEffect permanent = PermanentEffect.of(effectType, level);
        storageManager.saveEffectAsync(target.uuid(), target.knownName(), permanent)
                .whenComplete((result, throwable) -> runOnMainThread(() -> {
                    if (throwable != null) {
                        plugin.getLogger().log(Level.SEVERE, "Failed to save permanent effect for " + target.uuid(), throwable);
                        sendError(sender, "Failed to save effect for <yellow><player></yellow>. Check console logs.",
                                Placeholder.unparsed("player", target.displayName()));
                        return;
                    }

                    Player online = Bukkit.getPlayer(target.uuid());
                    if (online != null && online.isOnline()) {
                        storageManager.cacheEffect(target.uuid(), permanent);
                        effectManager.applyAssignedEffect(online, result.previousEffect(), permanent);
                    }

                    if (result.previousEffect() != null) {
                        sendSuccess(sender,
                                "Set <aqua><effect></aqua> <yellow>Level <level></yellow> as permanent effect for <white><player></white> "
                                        + "<gray>(replaced <previous> Level <prev_level>).</gray>",
                                Placeholder.unparsed("effect", permanent.effectKey()),
                                Placeholder.unparsed("level", String.valueOf(permanent.strength())),
                                Placeholder.unparsed("player", target.displayName()),
                                Placeholder.unparsed("previous", result.previousEffect().effectKey()),
                                Placeholder.unparsed("prev_level", String.valueOf(result.previousEffect().strength())));
                    } else if (result.removedFromWhitelist()) {
                        sendSuccess(sender,
                                "Assigned permanent effect <aqua><effect></aqua> <yellow>Level <level></yellow> to <white><player></white> "
                                        + "<gray>(removed from exclusion whitelist).</gray>",
                                Placeholder.unparsed("effect", permanent.effectKey()),
                                Placeholder.unparsed("level", String.valueOf(permanent.strength())),
                                Placeholder.unparsed("player", target.displayName()));
                    } else {
                        sendSuccess(sender,
                                "Assigned permanent effect <aqua><effect></aqua> <yellow>Level <level></yellow> to <white><player></white>.",
                                Placeholder.unparsed("effect", permanent.effectKey()),
                                Placeholder.unparsed("level", String.valueOf(permanent.strength())),
                                Placeholder.unparsed("player", target.displayName()));
                    }
                }));

        return Command.SINGLE_SUCCESS;
    }

    private int executeUpdate(CommandContext<CommandSourceStack> context) {
        CommandSender sender = context.getSource().getSender();
        PotionEffectType effectType = context.getArgument("effect", PotionEffectType.class);
        int level = IntegerArgumentType.getInteger(context, "level");
        String playerInput = StringArgumentType.getString(context, "player");

        TargetPlayer target = resolveTarget(playerInput);
        if (target == null) {
            sendError(sender, "Unknown player <yellow><input></yellow>. Use an online player name, cached offline player name, or UUID.",
                    Placeholder.unparsed("input", playerInput));
            return 0;
        }

        PermanentEffect newEffect = PermanentEffect.of(effectType, level);
        storageManager.updateExistingEffectAsync(target.uuid(), target.knownName(), newEffect)
                .whenComplete((result, throwable) -> runOnMainThread(() -> {
                    if (throwable != null) {
                        plugin.getLogger().log(Level.SEVERE, "Failed to update permanent effect for " + target.uuid(), throwable);
                        sendError(sender, "Failed to update effect for <yellow><player></yellow>. Check console logs.",
                                Placeholder.unparsed("player", target.displayName()));
                        return;
                    }

                    if (!result.updated()) {
                        sendError(sender,
                                "<white><player></white> does not have a permanent effect to update. Use <yellow>/orbital-potion add</yellow> instead.",
                                Placeholder.unparsed("player", target.displayName()));
                        return;
                    }

                    Player online = Bukkit.getPlayer(target.uuid());
                    if (online != null && online.isOnline()) {
                        storageManager.cacheEffect(target.uuid(), newEffect);
                        effectManager.applyAssignedEffect(online, result.previousEffect(), newEffect);
                    }

                    sendSuccess(sender,
                            "Updated <white><player></white>'s permanent effect to <aqua><effect></aqua> <yellow>Level <level></yellow>.",
                            Placeholder.unparsed("player", target.displayName()),
                            Placeholder.unparsed("effect", newEffect.effectKey()),
                            Placeholder.unparsed("level", String.valueOf(newEffect.strength())));
                }));

        return Command.SINGLE_SUCCESS;
    }

    private int executeDelete(CommandContext<CommandSourceStack> context) {
        CommandSender sender = context.getSource().getSender();
        PotionEffectType effectType = context.getArgument("effect", PotionEffectType.class);
        String playerInput = StringArgumentType.getString(context, "player");

        TargetPlayer target = resolveTarget(playerInput);
        if (target == null) {
            sendError(sender, "Unknown player <yellow><input></yellow>. Use an online player name, cached offline player name, or UUID.",
                    Placeholder.unparsed("input", playerInput));
            return 0;
        }

        String requestedKey = effectType.key().asString();
        storageManager.deleteMatchingEffectAsync(target.uuid(), effectType)
                .whenComplete((result, throwable) -> runOnMainThread(() -> {
                    if (throwable != null) {
                        plugin.getLogger().log(Level.SEVERE, "Failed to delete permanent effect for " + target.uuid(), throwable);
                        sendError(sender, "Failed to delete effect for <yellow><player></yellow>. Check console logs.",
                                Placeholder.unparsed("player", target.displayName()));
                        return;
                    }

                    handleDeleteResult(sender, target, requestedKey, effectType, result);
                }));

        return Command.SINGLE_SUCCESS;
    }

    private int executePermRemove(CommandContext<CommandSourceStack> context) {
        CommandSender sender = context.getSource().getSender();
        String playerInput = StringArgumentType.getString(context, "player");

        TargetPlayer target = resolveTarget(playerInput);
        if (target == null) {
            sendError(sender, "Unknown player <yellow><input></yellow>. Use an online player name, cached offline player name, or UUID.",
                    Placeholder.unparsed("input", playerInput));
            return 0;
        }

        storageManager.permRemovePlayerAsync(target.uuid(), target.knownName())
                .whenComplete((result, throwable) -> runOnMainThread(() -> {
                    if (throwable != null) {
                        plugin.getLogger().log(Level.SEVERE, "Failed to permanently remove effect for " + target.uuid(), throwable);
                        sendError(sender, "Failed to exclude <yellow><player></yellow>. Check console logs.",
                                Placeholder.unparsed("player", target.displayName()));
                        return;
                    }

                    storageManager.evictCache(target.uuid());
                    Player online = Bukkit.getPlayer(target.uuid());
                    if (online != null && online.isOnline() && result.previousEffect() != null) {
                        effectManager.removePermanentEffect(online, result.previousEffect().effectType());
                    }

                    if (result.previousEffectKey() != null) {
                        sendSuccess(sender,
                                "Removed permanent effect <aqua><effect></aqua> from <white><player></white> "
                                        + "and added them to the exclusion whitelist.",
                                Placeholder.unparsed("effect", result.previousEffectKey()),
                                Placeholder.unparsed("player", target.displayName()));
                    } else if (result.alreadyWhitelisted()) {
                        sendSuccess(sender,
                                "<white><player></white> is already on the exclusion whitelist and has no permanent effect.",
                                Placeholder.unparsed("player", target.displayName()));
                    } else {
                        sendSuccess(sender,
                                "Added <white><player></white> to the exclusion whitelist. "
                                        + "They will not automatically receive an effect on join.",
                                Placeholder.unparsed("player", target.displayName()));
                    }
                }));

        return Command.SINGLE_SUCCESS;
    }

    private void handleDeleteResult(
            CommandSender sender,
            TargetPlayer target,
            String requestedKey,
            PotionEffectType effectType,
            DeleteResult result
    ) {
        if (result.status() == DeleteStatus.NO_EFFECT) {
            sendError(sender, "<white><player></white> does not have any permanent effect.",
                    Placeholder.unparsed("player", target.displayName()));
            return;
        }

        if (result.status() == DeleteStatus.MISMATCH) {
            String actualKey = result.storedEffectKey() != null ? result.storedEffectKey() : "unknown";
            sendError(sender,
                    "<white><player></white>'s permanent effect is <aqua><actual></aqua>, not <aqua><requested></aqua>.",
                    Placeholder.unparsed("player", target.displayName()),
                    Placeholder.unparsed("actual", actualKey),
                    Placeholder.unparsed("requested", requestedKey));
            return;
        }

        storageManager.evictCache(target.uuid());
        Player online = Bukkit.getPlayer(target.uuid());
        if (online != null && online.isOnline()) {
            effectManager.removePermanentEffect(online, effectType);
        }

        sendSuccess(sender,
                "Removed permanent effect <aqua><effect></aqua> from <white><player></white>.",
                Placeholder.unparsed("effect", requestedKey),
                Placeholder.unparsed("player", target.displayName()));
    }

    private CompletableFuture<Suggestions> suggestPlayers(
            CommandContext<CommandSourceStack> context,
            SuggestionsBuilder builder
    ) {
        String remaining = builder.getRemaining().toLowerCase(Locale.ROOT);
        Set<String> candidates = new LinkedHashSet<>();

        for (Player online : Bukkit.getOnlinePlayers()) {
            candidates.add(online.getName());
        }
        candidates.addAll(storageManager.getKnownPlayerNames().values());

        for (String name : candidates) {
            if (name != null && name.toLowerCase(Locale.ROOT).startsWith(remaining)) {
                builder.suggest(name);
            }
        }
        return builder.buildFuture();
    }

    private @Nullable TargetPlayer resolveTarget(String input) {
        Player online = Bukkit.getPlayerExact(input);
        if (online != null) {
            return new TargetPlayer(online.getUniqueId(), online.getName(), online.getName());
        }

        try {
            UUID uuid = UUID.fromString(input);
            Player onlineByUuid = Bukkit.getPlayer(uuid);
            if (onlineByUuid != null) {
                return new TargetPlayer(uuid, onlineByUuid.getName(), onlineByUuid.getName());
            }
            OfflinePlayer offlineByUuid = Bukkit.getOfflinePlayer(uuid);
            String knownName = offlineByUuid.getName();
            if (knownName == null || knownName.isBlank()) {
                knownName = storageManager.getKnownPlayerNames().get(uuid);
            }
            String displayName = (knownName != null && !knownName.isBlank()) ? knownName : uuid.toString();
            return new TargetPlayer(uuid, knownName, displayName);
        } catch (IllegalArgumentException ignored) {
            // Not a UUID; fall back to cached offline player lookup.
        }

        OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(input);
        if (cached != null) {
            String knownName = cached.getName() != null ? cached.getName() : input;
            return new TargetPlayer(cached.getUniqueId(), knownName, knownName);
        }

        return null;
    }

    private void runOnMainThread(Runnable task) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    private void sendSuccess(
            CommandSender sender,
            String template,
            net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... resolvers
    ) {
        sender.sendMessage(MINI_MESSAGE.deserialize(PREFIX + "<green>" + template + "</green>", resolvers));
    }

    private void sendError(
            CommandSender sender,
            String template,
            net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... resolvers
    ) {
        sender.sendMessage(MINI_MESSAGE.deserialize(PREFIX + "<red>" + template + "</red>", resolvers));
    }

    private record TargetPlayer(UUID uuid, @Nullable String knownName, String displayName) {
    }
}
