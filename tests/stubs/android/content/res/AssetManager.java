package android.content.res;

/** Minimal AssetManager stub backed by the project's assets directory. */
public class AssetManager {
    public java.io.InputStream open(String name) throws java.io.IOException {
        String base = System.getProperty("mokuroku.assets", "assets");
        return new java.io.FileInputStream(new java.io.File(base, name));
    }
}
