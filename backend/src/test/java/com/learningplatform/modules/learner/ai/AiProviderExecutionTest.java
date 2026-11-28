package com.learningplatform.modules.learner.ai;

import java.net.http.HttpTimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class AiProviderExecutionTest {
    @Test void rejectedOutputRetriesOnceThenReturnsHonestOutcome() {
        var prepared=new AtomicInteger();var reserved=new AtomicInteger();var generated=new AtomicInteger();
        var accounted=new AtomicInteger();
        var outcome=AiProviderExecution.run(()->true,()->prepared.incrementAndGet(),
                ()->{reserved.incrementAndGet();return true;},context->{generated.incrementAndGet();return "rejected";},
                output->accounted.incrementAndGet(),(context,output)->false);
        assertThat(outcome.state()).isEqualTo(AiProviderExecution.State.REJECTED);
        assertThat(outcome.error()).isEqualTo("OUTPUT_REJECTED");
        assertThat(prepared.get()).isEqualTo(2);assertThat(reserved.get()).isEqualTo(2);
        assertThat(generated.get()).isEqualTo(2);assertThat(accounted.get()).isEqualTo(2);
    }
    @Test void unavailableOrRevokedContextNeverReservesOrCalls() {
        var calls=new AtomicInteger();var reservations=new AtomicInteger();
        var outcome=AiProviderExecution.run(()->true,()->(String)null,
                ()->{reservations.incrementAndGet();return true;},context->{calls.incrementAndGet();return "unused";},
                output->{},(context,output)->true);
        assertThat(outcome.error()).isEqualTo("MEMBERSHIP_REVOKED");
        var unavailable=AiProviderExecution.run(()->false,()->"context",
                ()->{reservations.incrementAndGet();return true;},context->{calls.incrementAndGet();return "unused";},
                output->{},(context,output)->true);
        assertThat(unavailable.error()).isEqualTo("PROVIDER_UNAVAILABLE");
        assertThat(calls.get()).isZero();assertThat(reservations.get()).isZero();
    }
    @Test void timeoutDoesNotRetryOrPretendAnAnswer() {
        var calls=new AtomicInteger();
        var outcome=AiProviderExecution.<String,String>run(()->true,()->"authorized",()->true,
                context->{calls.incrementAndGet();throw new HttpTimeoutException("fixture");},output->{},(context,output)->true);
        assertThat(outcome.state()).isEqualTo(AiProviderExecution.State.FAILED);
        assertThat(outcome.error()).isEqualTo("PROVIDER_RESULT_UNKNOWN");
        assertThat(outcome.output()).isNull();assertThat(calls.get()).isOne();
    }
    @Test void reservationLossAbortsRatherThanGenerating() {
        var calls=new AtomicInteger();
        var outcome=AiProviderExecution.run(()->true,()->"authorized",()->false,
                context->{calls.incrementAndGet();return "unused";},output->{},(context,output)->true);
        assertThat(outcome.state()).isEqualTo(AiProviderExecution.State.ABORTED);
        assertThat(calls.get()).isZero();
    }
}
