package fun.cuzzilla.smp.polish;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/** Thermal sights: the generated attachments.yml names TaCZ's three, and each gets TaCZ's tooltip line in the menu. */
class ThermalTooltipTest {
    @Test void theThreeThermalSightsAndTheirTooltips() throws Exception {
        YamlConfiguration y;
        try (var in = new InputStreamReader(ThermalTooltipTest.class.getResourceAsStream("/attachments.yml"), StandardCharsets.UTF_8)) {
            y = YamlConfiguration.loadConfiguration(in);
        }
        Map<String, String> vision = new TreeMap<>();
        var s = y.getConfigurationSection("vision");
        assertNotNull(s);
        for (String k : s.getKeys(false)) vision.put(k, s.getString(k));
        assertEquals(Map.of("scope_reap_ir", "THERMAL_WHITE_HOT", "scope_xl50", "THERMAL_WHITE_HOT",
                "sight_infitac_fmp13", "THERMAL_IRONBOW"), vision);
        for (String k : vision.keySet()) assertEquals("scope", y.getString("types." + k), k + " is an optic");
        assertEquals("+ White Hot Thermal Imaging", AttachMenu.thermal("THERMAL_WHITE_HOT"));
        assertEquals("+ Black Hot Thermal Imaging", AttachMenu.thermal("THERMAL_BLACK_HOT"));
        assertEquals("+ Ironbow Thermal Imaging", AttachMenu.thermal("THERMAL_IRONBOW"));
        assertNull(AttachMenu.thermal("NORMAL"));
        assertNull(AttachMenu.thermal(null));
    }
}
