package ai.resourcepack.dialogs.api;

/**
 * The way into the runtime bundled in the AuraEssentials extension. This API
 * is available to code loaded by that extension's class loader.
 *
 * <pre>{@code
 * DialogEngineAPI dialogs = DialogEngine.api();
 * dialogs.open(player, "shop:main", Map.of("coins", "120"));
 * }</pre>
 */
public final class DialogEngine {

    private static volatile DialogEngineAPI api;

    private DialogEngine() {}

    /**
     * The running engine.
     *
     * @throws IllegalStateException when the Aura extension has not initialized the runtime
     */
    public static DialogEngineAPI api() {
        DialogEngineAPI current = api;
        if (current == null) {
            throw new IllegalStateException("The Dialog Engine Aura extension is not initialized.");
        }
        return current;
    }

    /** True while the engine is enabled. */
    public static boolean isEnabled() {
        return api != null;
    }

    /** Internal: set by the Aura extension on enable and cleared on disable. */
    public static void set(DialogEngineAPI engine) {
        api = engine;
    }
}
