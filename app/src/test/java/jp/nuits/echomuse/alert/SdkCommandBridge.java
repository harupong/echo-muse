package jp.nuits.echomuse.alert;

import jp.nuits.muse.protocol.Command;
import kotlin.coroutines.Continuation;
import org.json.JSONObject;

/** Runs a command as the SDK does. Kotlin hides these internal members; Java sees their mangled names. */
public final class SdkCommandBridge {
    private SdkCommandBridge() {}

    public static Object execute(Command command, JSONObject params, Continuation<? super JSONObject> continuation) {
        return command.execute$core(params, continuation);
    }

    public static JSONObject spec(Command command) {
        return command.spec$core();
    }
}
