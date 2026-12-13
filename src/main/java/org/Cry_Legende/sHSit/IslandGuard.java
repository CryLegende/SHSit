package org.Cry_Legende.sHSit;

import com.bgsoftware.superiorskyblock.api.SuperiorSkyblockAPI;
import com.bgsoftware.superiorskyblock.api.island.Island;
import com.bgsoftware.superiorskyblock.api.island.IslandPrivilege;
import com.bgsoftware.superiorskyblock.api.wrappers.SuperiorPlayer;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.logging.Logger;

/**
 * Protection des îles SuperiorSkyblock2 : le privilège d'île « SIT » (« S'asseoir » dans le menu des permissions de
 * l'île) décide de toutes les poses de SHSit sur l'île : s'asseoir, s'allonger, ramper, tournoyer et monter sur la tête
 * d'un joueur, y compris les sièges des décorations. Il est accordé à tous les rôles par défaut, visiteurs compris ;
 * le chef de l'île le règle par rôle ou par joueur dans le menu des permissions.
 */
final class IslandGuard {

    static final String PRIVILEGE = "SIT";

    private final IslandPrivilege privilege;

    /** À appeler dans onLoad : SuperiorSkyblock2 lit les privilèges de ses rôles à son activation. */
    static void register(Logger logger) {
        try {
            for (IslandPrivilege known : IslandPrivilege.values()) {
                if (known.getName().equalsIgnoreCase(PRIVILEGE)) {
                    return;
                }
            }
            IslandPrivilege.register(PRIVILEGE);
        } catch (RuntimeException | LinkageError e) {
            logger.warning("Privilège d'île " + PRIVILEGE + " non enregistré : " + e);
        }
    }

    /** @throws IllegalStateException si le privilège n'est pas enregistré (le plugin tourne alors sans protection d'île) */
    IslandGuard() {
        IslandPrivilege found = null;
        for (IslandPrivilege known : IslandPrivilege.values()) {
            if (known.getName().equalsIgnoreCase(PRIVILEGE)) {
                found = known;
            }
        }
        if (found == null) {
            throw new IllegalStateException("privilège d'île " + PRIVILEGE + " non enregistré");
        }
        this.privilege = found;
    }

    boolean allows(Player player, Location where) {
        Island island = SuperiorSkyblockAPI.getIslandAt(where);
        // L'île spawn est publique : seules les régions WorldGuard y règlent l'assise
        if (island == null || island.isSpawn()) {
            return true;
        }
        SuperiorPlayer superiorPlayer = SuperiorSkyblockAPI.getPlayer(player);
        // hasPermission compte aussi le mode contournement des administrateurs
        return superiorPlayer != null && island.hasPermission(superiorPlayer, privilege);
    }
}
