package com.zestiex.orbitalpotions;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.tag.Tag;
import io.papermc.paper.registry.tag.TagKey;
import org.bukkit.Color;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionEffectTypeCategory;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Lightweight test-only {@link RegistryAccess} implementation loaded via {@code ServiceLoader}
 * so Paper's {@link PotionEffectType} constants can initialize outside a running server.
 */
public final class TestRegistryAccess implements RegistryAccess {
    private static final Set<String> INSTANT_KEYS = Set.of("instant_health", "instant_damage");
    private static final Map<NamespacedKey, PotionEffectType> MOB_EFFECTS = new ConcurrentHashMap<>();

    private static final class EmptyRegistryHolder {
        static final Registry<Keyed> INSTANCE = new EmptyRegistry();
    }

    private static final class MobEffectRegistryHolder {
        static final Registry<PotionEffectType> INSTANCE = new MobEffectRegistry();
    }

    @Override
    @SuppressWarnings({"unchecked", "deprecation", "removal"})
    public <T extends Keyed> @NotNull Registry<T> getRegistry(@NotNull Class<T> type) {
        if (type == PotionEffectType.class) {
            return (Registry<T>) MobEffectRegistryHolder.INSTANCE;
        }
        return emptyRegistry();
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends Keyed> @NotNull Registry<T> getRegistry(@NotNull RegistryKey<T> registryKey) {
        if (registryKey.equals(RegistryKey.MOB_EFFECT)) {
            return (Registry<T>) MobEffectRegistryHolder.INSTANCE;
        }
        return emptyRegistry();
    }

    public static @NotNull PotionEffectType effectType(@NotNull String rawKey) {
        NamespacedKey key = NamespacedKey.fromString(rawKey);
        if (key == null) {
            throw new IllegalArgumentException("Invalid key: " + rawKey);
        }
        return getOrCreate(key);
    }

    private static PotionEffectType getOrCreate(NamespacedKey key) {
        PotionEffectType existing = MOB_EFFECTS.get(key);
        if (existing != null) {
            return existing;
        }
        PotionEffectType created = new StubPotionEffectType(key, INSTANT_KEYS.contains(key.getKey()));
        PotionEffectType race = MOB_EFFECTS.putIfAbsent(key, created);
        return race != null ? race : created;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Keyed> Registry<T> emptyRegistry() {
        return (Registry<T>) EmptyRegistryHolder.INSTANCE;
    }

    private static final class EmptyRegistry implements Registry<Keyed> {
        @Override
        public @Nullable Keyed get(@NotNull NamespacedKey key) {
            return null;
        }

        @Override
        public @Nullable NamespacedKey getKey(@NotNull Keyed value) {
            return value.getKey();
        }

        @Override
        public boolean hasTag(@NotNull TagKey<Keyed> key) {
            return false;
        }

        @Override
        public @NotNull Tag<Keyed> getTag(@NotNull TagKey<Keyed> key) {
            throw new UnsupportedOperationException("No tags in test registry");
        }

        @Override
        public @NotNull Collection<Tag<Keyed>> getTags() {
            return List.of();
        }

        @Override
        public @NotNull Stream<Keyed> stream() {
            return Stream.empty();
        }

        @Override
        public @NotNull Stream<NamespacedKey> keyStream() {
            return Stream.empty();
        }

        @Override
        public int size() {
            return 0;
        }

        @Override
        public @NotNull Iterator<Keyed> iterator() {
            return List.<Keyed>of().iterator();
        }
    }

    private static final class MobEffectRegistry implements Registry<PotionEffectType> {
        @Override
        public @Nullable PotionEffectType get(@NotNull NamespacedKey key) {
            return getOrCreate(key);
        }

        @Override
        public @Nullable NamespacedKey getKey(@NotNull PotionEffectType value) {
            return value.getKey();
        }

        @Override
        public boolean hasTag(@NotNull TagKey<PotionEffectType> key) {
            return false;
        }

        @Override
        public @NotNull Tag<PotionEffectType> getTag(@NotNull TagKey<PotionEffectType> key) {
            throw new UnsupportedOperationException("No tags in test registry");
        }

        @Override
        public @NotNull Collection<Tag<PotionEffectType>> getTags() {
            return List.of();
        }

        @Override
        public @NotNull Stream<PotionEffectType> stream() {
            return MOB_EFFECTS.values().stream();
        }

        @Override
        public @NotNull Stream<NamespacedKey> keyStream() {
            return MOB_EFFECTS.keySet().stream();
        }

        @Override
        public int size() {
            return MOB_EFFECTS.size();
        }

        @Override
        public @NotNull Iterator<PotionEffectType> iterator() {
            return MOB_EFFECTS.values().iterator();
        }
    }

    @SuppressWarnings({"deprecation", "removal"})
    private static final class StubPotionEffectType extends PotionEffectType {
        private final NamespacedKey key;
        private final boolean instant;

        private StubPotionEffectType(NamespacedKey key, boolean instant) {
            this.key = key;
            this.instant = instant;
        }

        @Override
        public @NotNull PotionEffect createEffect(int duration, int amplifier) {
            return new PotionEffect(this, duration, amplifier);
        }

        @Override
        public boolean isInstant() {
            return instant;
        }

        @Override
        public @NotNull PotionEffectTypeCategory getCategory() {
            return PotionEffectTypeCategory.NEUTRAL;
        }

        @Override
        public @NotNull Color getColor() {
            return Color.WHITE;
        }

        @Override
        public double getDurationModifier() {
            return 1.0;
        }

        @Override
        public int getId() {
            return Math.abs(key.hashCode());
        }

        @Override
        public @NotNull String getName() {
            return key.getKey();
        }

        @Override
        public @NotNull Map<Attribute, AttributeModifier> getEffectAttributes() {
            return Map.of();
        }

        @Override
        public double getAttributeModifierAmount(@NotNull Attribute attribute, int effectAmplifier) {
            return 0.0;
        }

        @Override
        public @NotNull Category getEffectCategory() {
            return Category.NEUTRAL;
        }

        @Override
        public @NotNull NamespacedKey getKey() {
            return key;
        }

        @Override
        public @NotNull String getTranslationKey() {
            return "effect." + key.getNamespace() + "." + key.getKey();
        }

        @Override
        public @NotNull String translationKey() {
            return getTranslationKey();
        }
    }
}
