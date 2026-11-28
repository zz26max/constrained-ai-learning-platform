package com.learningplatform.modules.learner.ai;

import java.net.http.HttpTimeoutException;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Common bounded Provider execution loop. Scene adapters prepare an authorized minimal context,
 * reserve each external call, record usage and test output; their own transaction boundary
 * revalidates authorization/policy before committing the result.
 */
public final class AiProviderExecution {
    private AiProviderExecution() {}
    public enum State { ACCEPTED, REJECTED, FAILED, ABORTED }
    public record Outcome<O>(State state, O output, String error, Exception cause) {}
    @FunctionalInterface
    public interface Generate<C,O> { O call(C context) throws Exception; }

    public static <C,O> Outcome<O> run(BooleanSupplier available, Supplier<C> prepare,
            BooleanSupplier reserve, Generate<C,O> generate, Consumer<O> recordUsage,
            BiPredicate<C,O> accepts) {
        for (int call=0; call<2; call++) {
            if (!available.getAsBoolean())
                return new Outcome<>(State.FAILED,null,"PROVIDER_UNAVAILABLE",null);
            C context=prepare.get();
            if (context==null) return new Outcome<>(State.FAILED,null,"MEMBERSHIP_REVOKED",null);
            if (!reserve.getAsBoolean()) return new Outcome<>(State.ABORTED,null,null,null);
            O output;
            try {
                output=generate.call(context);
            } catch (HttpTimeoutException e) {
                return new Outcome<>(State.FAILED,null,"PROVIDER_RESULT_UNKNOWN",e);
            } catch (Exception e) {
                return new Outcome<>(State.FAILED,null,"PROVIDER_UNAVAILABLE",e);
            }
            if (output!=null) recordUsage.accept(output);
            if (accepts.test(context,output)) return new Outcome<>(State.ACCEPTED,output,null,null);
        }
        return new Outcome<>(State.REJECTED,null,"OUTPUT_REJECTED",null);
    }
}
