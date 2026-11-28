package cn.suishen.workshop.sound;

import androidx.annotation.Keep;
import java.util.function.BooleanSupplier;
import kotlin.jvm.functions.Function1;

/** Sherpa 2.0.3 looks up the concrete invoke(float[]): Integer signature through JNI. */
@Keep
final class SynthesisCallback implements Function1<float[], Integer> {
    private final BooleanSupplier active;
    SynthesisCallback(BooleanSupplier active) { this.active = active; }
    @Override public Integer invoke(float[] samples) { return active.getAsBoolean() ? 1 : 0; }
}
