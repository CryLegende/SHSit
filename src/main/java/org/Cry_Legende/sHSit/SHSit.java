package org.Cry_Legende.sHSit;

import org.Cry_Legende.socle.FichierConfig;
import org.Cry_Legende.socle.Socle;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * SHSit : s'asseoir, s'allonger, ramper, tournoyer et s'asseoir sur la tête des autres.
 * Les sièges sont des paquets (packetevents), pas des entités. Les protections d'île (SuperiorSkyblock2)
 * et de région (WorldGuard) sont facultatives : sans elles, seules les règles du plugin s'appliquent.
 */
public final class SHSit extends JavaPlugin {

    private YamlConfiguration config;
    private Settings settings;
    private Messages messages;
    private Sessions sessions;
    private RegionGuard regions;
    private PoseExpansion poses;

    @Override
    public void onLoad() {
        // Les flags doivent exister avant l'activation de WorldGuard, qui charge alors les régions.
        if (getServer().getPluginManager().getPlugin("WorldGuard") != null) {
            try {
                RegionGuard.registerFlags(getLogger());
            } catch (LinkageError e) {
                getLogger().warning("WorldGuard illisible, flags ignorés : " + e);
            }
        }
        // Le privilège d'île doit exister avant l'activation de SuperiorSkyblock2, qui lit alors les privilèges de ses rôles.
        if (getServer().getPluginManager().getPlugin("SuperiorSkyblock2") != null) {
            IslandGuard.register(getLogger());
        }
    }

    @Override
    public void onEnable() {
        Socle.demarrer(this);
        try {
            config = FichierConfig.charger(this, "config.yml");
        } catch (IOException | InvalidConfigurationException e) {
            getLogger().warning(e.getMessage() + ". Les valeurs du jar sont utilisées.");
            config = jarConfig();
        }
        settings = Settings.load(this, config);
        try {
            messages = Messages.load(this);
        } catch (IOException | InvalidConfigurationException e) {
            getLogger().warning(e.getMessage() + ". Les textes du jar sont utilisés.");
            messages = Messages.defaults(this);
        }

        if (getServer().getPluginManager().isPluginEnabled("WorldGuard")) {
            try {
                regions = new RegionGuard();
            } catch (LinkageError e) {
                getLogger().warning("WorldGuard illisible, protection des régions désactivée : " + e);
            }
        }
        IslandGuard islands = null;
        if (getServer().getPluginManager().isPluginEnabled("SuperiorSkyblock2")) {
            try {
                islands = new IslandGuard();
            } catch (IllegalStateException | LinkageError e) {
                getLogger().warning("SuperiorSkyblock2 illisible, protection des îles désactivée : " + e);
            }
        }

        sessions = new Sessions(this, regions, islands);
        SitListener listener = new SitListener(this, sessions);
        getServer().getPluginManager().registerEvents(listener, this);

        SitCommand executor = new SitCommand(this, sessions, listener);
        for (String name : new String[] {"sit", "lay", "spin", "bellyflop", "crawl", "shsit"}) {
            PluginCommand command = getCommand(name);
            if (command != null) {
                command.setExecutor(executor);
                command.setTabCompleter(executor);
            }
        }
        sessions.startJanitor();
        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            try {
                poses = new PoseExpansion(this, sessions);
                poses.register();
            } catch (LinkageError e) {
                getLogger().warning("PlaceholderAPI illisible, %shsit_pose% indisponible : " + e);
            }
        }
        getLogger().info("SHSit prêt (" + settings.enabled.size() + " fonctions, " + settings.seatBlocks.size()
                + " types de blocs, île : " + (islands != null ? "oui" : "non") + ", régions : "
                + (regions != null ? "oui" : "non") + ").");
    }

    @Override
    public void onDisable() {
        if (poses != null) {
            poses.unregister();
        }
        if (sessions != null) {
            sessions.releaseAll();
        }
    }

    Settings settings() {
        return settings;
    }

    Messages messages() {
        return messages;
    }

    RegionGuard regions() {
        return regions;
    }

    /**
     * Relit config.yml et messages.yml (et y ajoute les options nouvelles du jar). Les deux sont lus à part et ne
     * remplacent l'état en cours que s'ils sont valides ; sinon l'ancienne configuration reste active et l'exception
     * porte le fichier en cause.
     */
    void reload() throws ReloadException {
        YamlConfiguration loadedConfig;
        try {
            loadedConfig = FichierConfig.charger(this, "config.yml");
        } catch (IOException | InvalidConfigurationException e) {
            throw new ReloadException("config.yml", e);
        }
        Messages loaded;
        try {
            loaded = Messages.load(this);
        } catch (IOException | InvalidConfigurationException e) {
            throw new ReloadException("messages.yml", e);
        }
        config = loadedConfig;
        settings = Settings.load(this, config);
        messages = loaded;
    }

    /** config.yml du jar, quand celui du serveur est illisible au démarrage. */
    private YamlConfiguration jarConfig() {
        try (InputStream in = getResource("config.yml")) {
            return in == null ? new YamlConfiguration()
                    : YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return new YamlConfiguration();
        }
    }

    /** Fichier de configuration illisible pendant un reload. */
    static final class ReloadException extends Exception {

        final String file;

        ReloadException(String file, Throwable cause) {
            super(reason(cause), cause);
            this.file = file;
        }

        /** Le problème et sa ligne, sans le nom du fichier que le message donne déjà. */
        private static String reason(Throwable cause) {
            Throwable clear = cause.getCause() instanceof InvalidConfigurationException inside ? inside : cause;
            return clear.getMessage() == null ? clear.toString() : clear.getMessage();
        }
    }
}
