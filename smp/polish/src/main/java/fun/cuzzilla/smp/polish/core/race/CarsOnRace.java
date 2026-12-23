package fun.cuzzilla.smp.polish.core.race;

/**
 * Where cars run (docs/RACING-PLAN.md § Needs 1): the cars' netcode on the smp's season worlds as before, and on the
 * racing server; survival cars (items, the registry, fuel, wear, trunks, recipes) never on the racing server, where the
 * only cars are the race cars the plugin spawns. Pure, so every combination is tested.
 */
public final class CarsOnRace {
    private CarsOnRace() {
    }

    /** CarNet runs: cars.enabled, and a season world here or this is the racing server. */
    public static boolean net(boolean carsEnabled, boolean seasonWorlds, boolean raceServer) {
        return carsEnabled && (seasonWorlds || raceServer);
    }

    /** SurvivalCars runs: the netcode does and this isn't the racing server. */
    public static boolean survival(boolean netOn, boolean raceServer) {
        return netOn && !raceServer;
    }
}
