package com.craterfall.model;

import com.craterfall.model.GameEnums.WeaponId;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * Android/D8-safe POJO describing weapon ballistics and blast specs.
 * Exposes standard JavaBean getters alongside legacy accessor methods.
 */
public final class WeaponSpec {
    public static final int WORLD_WIDTH = 640;
    public static final int WORLD_HEIGHT = 360;
    public static final int MAX_FUEL_PER_TURN = 90;
    public static final double GRAVITY = 155.0;
    public static final int UNIT_RADIUS = 8;

    public static final Map<WeaponId, WeaponSpec> SPECS = new EnumMap<>(WeaponId.class);

    static {
        SPECS.put(WeaponId.SHELL, new WeaponSpec(
                WeaponId.SHELL, "Standard Shell", "Balanced blast, unlimited", 32, 22, 1.0, -1, 1, 0));
        SPECS.put(WeaponId.MORTAR, new WeaponSpec(
                WeaponId.MORTAR, "Heavy Mortar", "Wide crater & high damage", 48, 36, 0.88, 2, 1, 0));
        SPECS.put(WeaponId.CLUSTER, new WeaponSpec(
                WeaponId.CLUSTER, "Cluster Bomb", "Splits into 3 airburst shells", 20, 16, 0.96, 2, 3, 0));
        SPECS.put(WeaponId.DRILL, new WeaponSpec(
                WeaponId.DRILL, "Bunker Buster", "Burrows through cover", 40, 24, 1.04, 2, 1, 11));
    }

    private final WeaponId id;
    private final String name;
    private final String shortDesc;
    private final int damage;
    private final int blastRadius;
    private final double speedMultiplier;
    private final int initialAmmo;
    private final int clusterCount;
    private final int drillDepth;

    @JsonCreator
    public WeaponSpec(
            @JsonProperty("id") WeaponId id,
            @JsonProperty("name") String name,
            @JsonProperty("shortDesc") String shortDesc,
            @JsonProperty("damage") int damage,
            @JsonProperty("blastRadius") int blastRadius,
            @JsonProperty("speedMultiplier") double speedMultiplier,
            @JsonProperty("initialAmmo") int initialAmmo,
            @JsonProperty("clusterCount") int clusterCount,
            @JsonProperty("drillDepth") int drillDepth
    ) {
        this.id = id;
        this.name = name;
        this.shortDesc = shortDesc;
        this.damage = damage;
        this.blastRadius = blastRadius;
        this.speedMultiplier = speedMultiplier;
        this.initialAmmo = initialAmmo;
        this.clusterCount = clusterCount;
        this.drillDepth = drillDepth;
    }

    public static WeaponSpec of(WeaponId id) {
        WeaponSpec spec = SPECS.get(id);
        return spec != null ? spec : SPECS.get(WeaponId.SHELL);
    }

    public WeaponId getId() { return id; }
    public String getName() { return name; }
    public String getShortDesc() { return shortDesc; }
    public int getDamage() { return damage; }
    public int getBlastRadius() { return blastRadius; }
    public double getSpeedMultiplier() { return speedMultiplier; }
    public int getInitialAmmo() { return initialAmmo; }
    public int getClusterCount() { return clusterCount; }
    public int getDrillDepth() { return drillDepth; }

    // Legacy record-style accessors
    public WeaponId id() { return id; }
    public String name() { return name; }
    public String shortDesc() { return shortDesc; }
    public int damage() { return damage; }
    public int blastRadius() { return blastRadius; }
    public double speedMultiplier() { return speedMultiplier; }
    public int initialAmmo() { return initialAmmo; }
    public int clusterCount() { return clusterCount; }
    public int drillDepth() { return drillDepth; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof WeaponSpec)) return false;
        WeaponSpec that = (WeaponSpec) o;
        return damage == that.damage
                && blastRadius == that.blastRadius
                && Double.compare(that.speedMultiplier, speedMultiplier) == 0
                && initialAmmo == that.initialAmmo
                && clusterCount == that.clusterCount
                && drillDepth == that.drillDepth
                && id == that.id
                && Objects.equals(name, that.name)
                && Objects.equals(shortDesc, that.shortDesc);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, name, shortDesc, damage, blastRadius, speedMultiplier, initialAmmo, clusterCount, drillDepth);
    }

    @Override
    public String toString() {
        return "WeaponSpec{id=" + id + ", name='" + name + "', damage=" + damage + "}";
    }
}
