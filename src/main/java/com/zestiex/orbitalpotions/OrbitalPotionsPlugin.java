package com.zestiex.orbitalpotions;

import com.zestiex.orbitalpotions.command.PotionCommand;
import com.zestiex.orbitalpotions.effect.EffectManager;
import com.zestiex.orbitalpotions.listener.EffectListener;
import com.zestiex.orbitalpotions.pool.PoolManager;
import com.zestiex.orbitalpotions.storage.StorageManager;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Main entrypoint for the OrbitalPotions Paper plugin.
 */
public final class OrbitalPotionsPlugin extends JavaPlugin {
    private PoolManager poolManager;
    private StorageManager storageManager;
    private EffectManager effectManager;

    @Override
    public void onEnable() {
        Path dataDir = getDataFolder().toPath();

        this.poolManager = new PoolManager(dataDir, getLogger());
        this.poolManager.load();

        this.storageManager = new StorageManager(dataDir, getLogger());
        try {
            this.storageManager.initialize();
        } catch (SQLException ex) {
            getLogger().log(Level.SEVERE, "Failed to initialize SQLite database; disabling OrbitalPotions.", ex);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        this.effectManager = new EffectManager(this, storageManager);

        EffectListener effectListener = new EffectListener(this, poolManager, storageManager, effectManager);
        getServer().getPluginManager().registerEvents(effectListener, this);

        PotionCommand potionCommand = new PotionCommand(this, storageManager, effectManager);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event ->
                event.registrar().register(
                        potionCommand.build(),
                        "Manage players' permanent potion effects"
                )
        );

        loadAlreadyOnlinePlayers();
        getLogger().info("OrbitalPotions enabled with " + poolManager.getPoolSize() + " pool effect(s).");
    }

    @Override
    public void onDisable() {
        if (storageManager != null) {
            storageManager.shutdown();
        }
        if (effectManager != null) {
            effectManager.clearState();
        }
        getLogger().info("OrbitalPotions disabled.");
    }

    private void loadAlreadyOnlinePlayers() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID uuid = player.getUniqueId();
            String name = player.getName();
            storageManager.loadOrAssignEffectAsync(uuid, name, poolManager::pickRandom)
                    .whenComplete((result, throwable) -> {
                        if (throwable != null) {
                            getLogger().log(
                                    Level.SEVERE,
                                    "Failed to load permanent effect for online player " + name + " (" + uuid + ").",
                                    throwable
                            );
                            return;
                        }
                        if (!isEnabled()) {
                            return;
                        }
                        Bukkit.getScheduler().runTask(this, () -> {
                            if (!player.isOnline()) {
                                storageManager.evictCache(uuid);
                                return;
                            }
                            if (result.whitelisted()) {
                                storageManager.evictCache(uuid);
                                if (result.effectToClear() != null) {
                                    effectManager.removeInfiniteEffect(player, result.effectToClear());
                                }
                                return;
                            }
                            if (result.effect() != null) {
                                storageManager.cacheEffect(uuid, result.effect());
                                effectManager.ensurePermanentEffect(player);
                            }
                        });
                    });
        }
    }
}
