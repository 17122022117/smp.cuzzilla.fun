package fun.cuzzilla.smp.polish;

import java.awt.Color;
import org.bukkit.World;
import xyz.jpenilla.squaremap.api.BukkitAdapter;
import xyz.jpenilla.squaremap.api.Key;
import xyz.jpenilla.squaremap.api.MapWorld;
import xyz.jpenilla.squaremap.api.Point;
import xyz.jpenilla.squaremap.api.SimpleLayerProvider;
import xyz.jpenilla.squaremap.api.SquaremapProvider;
import xyz.jpenilla.squaremap.api.marker.Marker;
import xyz.jpenilla.squaremap.api.marker.MarkerOptions;

/**
 * Chest shops on the web map (squaremap layer "Shops", the DropMarkers route): a small dot per listed shop whose owner
 * shows its location, with what it sells as the hover. Only loaded when squaremap is enabled (ShopDirectory checks).
 * The map is behind the Discord login like the rest of the site; hidden shops never get a marker.
 */
final class ShopMarkers {
    private static final Key LAYER = Key.of("smp_shops");

    private ShopMarkers() {
    }

    private static SimpleLayerProvider layer(World w) {
        MapWorld mw = SquaremapProvider.get().getWorldIfEnabled(BukkitAdapter.worldIdentifier(w)).orElse(null);
        if (mw == null) return null;
        if (mw.layerRegistry().hasEntry(LAYER)) return (SimpleLayerProvider) mw.layerRegistry().get(LAYER);
        SimpleLayerProvider p = SimpleLayerProvider.builder("Shops").showControls(true).defaultHidden(false)
                .layerPriority(2).zIndex(450).build();
        mw.layerRegistry().register(LAYER, p);
        return p;
    }

    private static Key key(String shopId) {
        return Key.of("shop_" + shopId.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9_]", "_"));
    }

    static void show(World w, String shopId, int x, int z, String label) {
        SimpleLayerProvider p = layer(w);
        if (p == null) return;
        Color ember = new Color(0xc8, 0xa2, 0x4a);
        p.addMarker(key(shopId), Marker.circle(Point.of(x + 0.5, z + 0.5), 3).markerOptions(MarkerOptions.builder()
                .strokeColor(ember).strokeWeight(2).fillColor(ember).fillOpacity(0.6).hoverTooltip(escape(label)).build()));
    }

    /** Test probe: the keys really on squaremap's "Shops" layer of that world (what the web map serves). */
    static java.util.List<String> layerKeys(World w) {
        SimpleLayerProvider p = layer(w);
        if (p == null) return java.util.List.of();
        java.util.List<String> l = new java.util.ArrayList<>();
        for (Key k : p.registeredMarkers().keySet()) l.add(k.getKey());
        return l;
    }

    static void clear(World w, String shopId) {
        SimpleLayerProvider p = layer(w);
        if (p != null) p.removeMarker(key(shopId));
    }

    /** squaremap shows the tooltip as HTML: item names can be renamed by players. */
    static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
