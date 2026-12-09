package fun.cuzzilla.smp.polish;

import java.awt.Color;
import org.bukkit.World;
import xyz.jpenilla.squaremap.api.BukkitAdapter;
import xyz.jpenilla.squaremap.api.Key;
import xyz.jpenilla.squaremap.api.MapWorld;
import xyz.jpenilla.squaremap.api.SimpleLayerProvider;
import xyz.jpenilla.squaremap.api.SquaremapProvider;
import xyz.jpenilla.squaremap.api.marker.Marker;
import xyz.jpenilla.squaremap.api.marker.MarkerOptions;
import xyz.jpenilla.squaremap.api.Point;

/**
 * The Signal Drop pin on the web map (squaremap layer "signal drops"). Only loaded when squaremap is enabled, so the
 * plugin works without it (SignalDrops checks first). The map is behind the Discord login like the rest of the site.
 */
final class DropMarkers {
    private static final Key LAYER = Key.of("smp_signal_drops");
    private static final Key POD = Key.of("signal_pod");

    private DropMarkers() {
    }

    private static SimpleLayerProvider layer(World w) {
        MapWorld mw = SquaremapProvider.get().getWorldIfEnabled(BukkitAdapter.worldIdentifier(w)).orElse(null);
        if (mw == null) return null;
        if (mw.layerRegistry().hasEntry(LAYER)) return (SimpleLayerProvider) mw.layerRegistry().get(LAYER);
        SimpleLayerProvider p = SimpleLayerProvider.builder("Signal drops").showControls(true).defaultHidden(false)
                .layerPriority(1).zIndex(500).build();
        mw.layerRegistry().register(LAYER, p);
        return p;
    }

    static void show(World w, int x, int z, String label) {
        SimpleLayerProvider p = layer(w);
        if (p == null) return;
        Color glow = new Color(0x8f, 0xd1, 0x9e);
        p.addMarker(POD, Marker.circle(Point.of(x + 0.5, z + 0.5), 24).markerOptions(MarkerOptions.builder()
                .strokeColor(glow).strokeWeight(3).fillColor(glow).fillOpacity(0.35).hoverTooltip(label).build()));
    }

    static void clear(World w) {
        SimpleLayerProvider p = layer(w);
        if (p != null) p.removeMarker(POD);
    }

    static boolean shown(World w) {
        SimpleLayerProvider p = layer(w);
        return p != null && p.hasMarker(POD);
    }
}
