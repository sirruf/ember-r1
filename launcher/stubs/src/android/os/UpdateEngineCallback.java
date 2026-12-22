package android.os;

/** Compile-time stub of the @SystemApi class; the device provides the real one. Not packaged (compileOnly). */
public abstract class UpdateEngineCallback {
    public abstract void onStatusUpdate(int status, float percent);
    public abstract void onPayloadApplicationComplete(int errorCode);
}
