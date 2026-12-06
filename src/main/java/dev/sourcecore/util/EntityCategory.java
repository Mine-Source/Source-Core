package dev.sourcecore.util;

import org.bukkit.entity.Ambient;
import org.bukkit.entity.Animals;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Item;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Villager;
import org.bukkit.entity.WaterMob;
import org.bukkit.entity.WanderingTrader;

/** Categorías de entidades usadas por el analizador, el limitador y la limpieza segura. */
public enum EntityCategory {
    ITEM,
    XP_ORB,
    HOSTILE,
    ANIMAL,
    VILLAGER,
    WATER,
    AMBIENT,
    VEHICLE,
    PROJECTILE,
    ARMOR_STAND,
    OTHER_LIVING,
    OTHER;

    /**
     * Si el limitador de entidades puede controlar la categoría. Solo se intercepta {@code CreatureSpawnEvent}, que
     * cubre criaturas vivas; ítems, orbes, vehículos, proyectiles y armor stands no pasan por ese evento y por tanto
     * no se pueden limitar de forma fiable (solo se analizan).
     */
    public boolean limitable() {
        return switch (this) {
            case HOSTILE, ANIMAL, VILLAGER, WATER, AMBIENT, OTHER_LIVING -> true;
            default -> false;
        };
    }

    public static EntityCategory of(Entity entity) {
        if (entity instanceof Item) {
            return ITEM;
        }
        if (entity instanceof ExperienceOrb) {
            return XP_ORB;
        }
        if (entity instanceof Villager || entity instanceof WanderingTrader) {
            return VILLAGER;
        }
        if (entity instanceof Monster || entity instanceof Enemy) {
            return HOSTILE;
        }
        if (entity instanceof Animals) {
            return ANIMAL;
        }
        if (entity instanceof WaterMob) {
            return WATER;
        }
        if (entity instanceof Ambient) {
            return AMBIENT;
        }
        if (entity instanceof Minecart || entity instanceof Boat) {
            return VEHICLE;
        }
        if (entity instanceof Projectile) {
            return PROJECTILE;
        }
        if (entity instanceof ArmorStand) {
            return ARMOR_STAND;
        }
        if (entity instanceof Player) {
            return OTHER;
        }
        if (entity instanceof org.bukkit.entity.LivingEntity) {
            return OTHER_LIVING;
        }
        return OTHER;
    }
}
