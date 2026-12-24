package org.Cry_Legende.sHSit;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Chaque refus a son texte, et un fichier illisible est nommé une seule fois. */
class TextesTest {

    private static YamlConfiguration messages() {
        return YamlConfiguration.loadConfiguration(new InputStreamReader(
                Objects.requireNonNull(TextesTest.class.getResourceAsStream("/messages.yml")), StandardCharsets.UTF_8));
    }

    @Test
    void chaqueRefusAUnTexte() {
        YamlConfiguration jar = messages();
        for (Sessions.Result result : Sessions.Result.values()) {
            if (result == Sessions.Result.OK) {
                continue;
            }
            assertNotNull(result.message, result.name());
            assertTrue(jar.isString(result.message) && !jar.getString(result.message).isEmpty(), result.name() + " : " + result.message);
        }
    }

    @Test
    void leFichierIllisibleNEstPasNommeDeuxFois() {
        InvalidConfigurationException socle = new InvalidConfigurationException("config.yml, ligne 12 : un guillemet ouvert et jamais refermé",
                new InvalidConfigurationException("ligne 12 : un guillemet ouvert et jamais refermé"));
        SHSit.ReloadException refus = new SHSit.ReloadException("config.yml", socle);
        assertEquals("config.yml", refus.file);
        assertEquals("ligne 12 : un guillemet ouvert et jamais refermé", refus.getMessage());
    }
}
