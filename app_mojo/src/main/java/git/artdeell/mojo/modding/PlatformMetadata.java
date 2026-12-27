package git.artdeell.mojo.modding;

import me.andreasmelone.basicmodinfoparser.platform.Platform;

/**
 * Additional instance metadata for modding
 */
public class PlatformMetadata {
    public String modloaderVersion;
    public String gameVersion;
    public Platform platform;

    protected PlatformMetadata() {}

    public PlatformMetadata(String modloaderVersion, String gameVersion, Platform platform) {
        this.modloaderVersion = modloaderVersion;
        this.gameVersion = gameVersion;
        this.platform = platform;
    }

    public String getLoaderName() {
        if(platform == null) return null;
        switch (platform) {
            case FABRIC: return "fabric";
            case QUILT: return "quilt";
            case NEOFORGE: return "neoforge";
            case FORGE:
            case FORGE_LEGACY: return "forge";
            default: return null;
        }
    }
}
