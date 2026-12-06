package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CommandNamesTest {
    @Test void baseStripsSlashNamespaceArgsAndCase() {
        assertEquals("vault", CommandNames.base("/smppolish:Vault open 1"));
        assertEquals("warp", CommandNames.base("/warp set x"));
        assertEquals("image", CommandNames.base("/minecraft:smppolish:image"));
        assertEquals("go", CommandNames.base("go"));
    }

    @Test void sideServerTreeIsAnAllowlist() {
        Set<String> own = Set.of("kit", "spawn");
        for (String shown : new String[] {"kit", "spawn", "msg", "help", "?"})
            assertTrue(CommandNames.sideServerShows(shown, own), shown);
        for (String hidden : new String[] {"about", "version", "ver", "plugins", "pl", "icanhasbukkit", "bukkit:help",
                "minecraft:msg", "smppolish:kit", "smppolish", "vault", "stats", "reload", "paper", "spark"})
            assertFalse(CommandNames.sideServerShows(hidden, own), hidden);
    }
}
