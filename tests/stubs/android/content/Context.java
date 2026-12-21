package android.content;

/** Minimal Context stub for running tokenizer tests outside Android. */
public class Context {
    public android.content.res.AssetManager getAssets() {
        return new android.content.res.AssetManager();
    }
}
